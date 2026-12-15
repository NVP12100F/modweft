package mcbridge.bridgemap;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * class 文件的读写器。
 *
 * 能力分三层：
 *   1. 改常量池里的 Utf8（重映射用）—— 不动任何结构，只换字符串
 *   2. 往常量池末尾追加条目（注入用）—— 原有下标全不变，只加新的
 *   3. 定位方法、重写它的 Code 属性（注入用）—— 在方法头插指令，并平移所有受影响的偏移
 *
 * 第 2 点是关键：class 文件里常量池之后的结构引用的都是**下标**，
 * 所以往末尾追加新条目完全安全；只要不删不改已有下标，body 里一个字节都不用动。
 *
 * 第 3 点才是真正的活。插入指令之后，所有跟"字节码位置"有关的东西都要跟着挪：
 *   - exception_table 的 start_pc / end_pc / handler_pc
 *   - LineNumberTable 的 start_pc
 *   - StackMapTable 的 offset_delta（只影响第一个帧，因为它是绝对偏移）
 * 漏掉任何一处，JVM 要么 VerifyError，要么把异常处理器指到错误的位置。
 */
public final class ClassFile {

    private static final int LDC_W = 0x13;
    private static final int INVOKESTATIC = 0xB8;
    private static final int INVOKEVIRTUAL = 0xB6;
    private static final int NOP = 0x00;
    private static final int RETURN = 0xB1;
    private static final int IRETURN = 0xAC;
    private static final int LRETURN = 0xAD;
    private static final int FRETURN = 0xAE;
    private static final int DRETURN = 0xAF;
    private static final int ARETURN = 0xB0;
    /** aload_0：把 this 推上栈，给"要拿到被调用对象"的注入点用。 */
    private static final int ALOAD_0 = 0x2A;

    /**
     * 注入序列固定 8 字节：ldc_w(3) + invokestatic(3) + nop + nop。
     *
     * 为什么非得是 4 的倍数：tableswitch / lookupswitch 的 padding 是
     * "补齐到 4 字节边界"算出来的，长度取决于这条指令自己的偏移 % 4。
     * 注入 6 字节会让偏移余数从 1 变成 3（或从 2 变成 0），padding 就该跟着变；
     * padding 一变，code 长度又变，所有偏移表要重算 —— 连锁下去没法收。
     *
     * 取 8 就把这个余数钉死：任何指令的偏移都平移 8，% 4 不变，
     * 于是 padding 原样合法，switch 一个都不用碰。
     * 代价只是每个调用点多两个空转的 nop。
     */
    private static final int INJECT_LEN = 8;

    private final byte[] header;        // magic(4) + minor(2) + major(2)
    private int cpCount;
    private Entry[] entries;
    private byte[] body;                // 常量池之后的所有字节

    private ClassFile(byte[] source) {
        this.header = Arrays.copyOfRange(source, 0, 8);
        int p = 8;
        this.cpCount = u2(source, p);
        p += 2;

        this.entries = new Entry[cpCount];
        for (int i = 1; i < cpCount; i++) {
            int tag = source[p] & 0xFF;
            int afterTag = p + 1;
            String utf8 = null;
            switch (tag) {
                case 1: {
                    int len = u2(source, afterTag);
                    p = afterTag + 2 + len;
                    utf8 = decodeModifiedUtf8(source, afterTag + 2, len);
                    break;
                }
                case 3, 4:
                    p = afterTag + 4;
                    break;
                case 5, 6:
                    p = afterTag + 8;
                    i++;
                    break;
                case 7, 8, 16, 19, 20:
                    p = afterTag + 2;
                    break;
                case 9, 10, 11, 12, 17, 18:
                    p = afterTag + 4;
                    break;
                case 15:
                    p = afterTag + 3;
                    break;
                default:
                    throw new IllegalArgumentException("未知常量池 tag " + tag);
            }
            byte[] raw = utf8 == null ? Arrays.copyOfRange(source, afterTag, p) : null;
            entries[i] = new Entry(tag, raw, utf8);
        }
        this.body = Arrays.copyOfRange(source, p, source.length);
    }

    public static ClassFile parse(byte[] bytes) {
        if (bytes == null || bytes.length < 10) {
            throw new IllegalArgumentException("不是合法的 class 文件：太短");
        }
        if ((bytes[0] & 0xFF) != 0xCA || (bytes[1] & 0xFF) != 0xFE
                || (bytes[2] & 0xFF) != 0xBA || (bytes[3] & 0xFF) != 0xBE) {
            throw new IllegalArgumentException("不是合法的 class 文件：magic 不对");
        }
        return new ClassFile(bytes);
    }

    public int constantPoolCount() {
        return cpCount;
    }

    public String utf8(int index) {
        if (index <= 0 || index >= cpCount) {
            return null;
        }
        Entry e = entries[index];
        return e == null ? null : e.utf8;
    }

    public void setUtf8(int index, String value) {
        Entry e = entries[index];
        if (e == null || e.utf8 == null) {
            throw new IllegalArgumentException("常量池 #" + index + " 不是 Utf8");
        }
        e.utf8 = value;
    }

    // ---------------------------------------------------------------- 追加常量池

    public int addUtf8(String value) {
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 1 && value.equals(e.utf8)) {
                return i;
            }
        }
        return append(1, null, value);
    }

    public int addClass(String internalName) {
        int nameIdx = addUtf8(internalName);
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 7 && u2(e.raw, 0) == nameIdx) {
                return i;
            }
        }
        return append(7, new byte[]{(byte) (nameIdx >> 8), (byte) nameIdx}, null);
    }

    public int addString(String value) {
        int utf8Idx = addUtf8(value);
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 8 && u2(e.raw, 0) == utf8Idx) {
                return i;
            }
        }
        return append(8, new byte[]{(byte) (utf8Idx >> 8), (byte) utf8Idx}, null);
    }

    public int addInteger(int value) {
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 3 && u4(e.raw, 0) == value) {
                return i;
            }
        }
        return append(3, new byte[]{(byte) (value >>> 24), (byte) (value >>> 16),
                (byte) (value >>> 8), (byte) value}, null);
    }

    public int addNameAndType(String name, String descriptor) {
        int n = addUtf8(name);
        int d = addUtf8(descriptor);
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 12 && u2(e.raw, 0) == n && u2(e.raw, 2) == d) {
                return i;
            }
        }
        return append(12, new byte[]{(byte) (n >> 8), (byte) n, (byte) (d >> 8), (byte) d}, null);
    }

    public int addMethodRef(int classIdx, int nameAndTypeIdx) {
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 10 && u2(e.raw, 0) == classIdx && u2(e.raw, 2) == nameAndTypeIdx) {
                return i;
            }
        }
        return append(10, new byte[]{(byte) (classIdx >> 8), (byte) classIdx,
                (byte) (nameAndTypeIdx >> 8), (byte) nameAndTypeIdx}, null);
    }

    /** InterfaceMethodref（tag 11）：owner 是 interface 时必须用它，否则 ICCE。 */
    public int addInterfaceMethodRef(int classIdx, int nameAndTypeIdx) {
        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e != null && e.tag == 11 && u2(e.raw, 0) == classIdx && u2(e.raw, 2) == nameAndTypeIdx) {
                return i;
            }
        }
        return append(11, new byte[]{(byte) (classIdx >> 8), (byte) classIdx,
                (byte) (nameAndTypeIdx >> 8), (byte) nameAndTypeIdx}, null);
    }

    /** 按 owner 是不是 interface 自动选 Methodref / InterfaceMethodref。 */
    public int addMethodRefFor(String ownerInternal, String name, String desc) {
        int ci = addClass(ownerInternal);
        int nat = addNameAndType(name, desc);
        if (ownerIsInterface(ownerInternal)) {
            return addInterfaceMethodRef(ci, nat);
        }
        return addMethodRef(ci, nat);
    }

    private boolean ownerIsInterface(String ownerInternal) {
        try (java.io.InputStream in = ClassLoader.getSystemResourceAsStream(ownerInternal + ".class")) {
            if (in == null) {
                return false;
            }
            return ClassFile.parse(in.readAllBytes()).isInterface();
        } catch (Throwable t) {
            return false;
        }
    }

    private int append(int tag, byte[] raw, String utf8) {
        if (cpCount >= entries.length) {
            entries = Arrays.copyOf(entries, Math.max(entries.length * 2, cpCount + 8));
        }
        entries[cpCount] = new Entry(tag, raw, utf8);
        cpCount++;
        return cpCount - 1;
    }

    // ---------------------------------------------------------------- 方法注入

    /** HEAD 注入，额外把第 localIndex 个局部变量压栈传给钩子。 */
    public byte[] injectHeadLoadLocal(String methodName, String methodDescriptor,
                                      int localIndex, String marker, String recordOwner,
                                      String recordName, String recordDesc) throws IOException {
        int stringIdx = addString(marker);
        int ownerIdx = addClass(recordOwner);
        int natIdx = addNameAndType(recordName, recordDesc);
        int methodIdx = addMethodRef(ownerIdx, natIdx);

        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        byte[] newCode = new byte[INJECT_LEN + codeLength];
        newCode[0] = (byte) LDC_W;
        writeU2(newCode, 1, stringIdx);
        newCode[3] = (byte) 0x19; // aload
        newCode[4] = (byte) localIndex;
        newCode[5] = (byte) INVOKESTATIC;
        writeU2(newCode, 6, methodIdx);
        System.arraycopy(body, codeStart, newCode, INJECT_LEN, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            int s = u2(body, src);
            int e = u2(body, src + 2);
            int h = u2(body, src + 4);
            writeU2(newExceptionTable, dst, s >= 0 ? s + INJECT_LEN : s);
            writeU2(newExceptionTable, dst + 2, e >= 0 ? e + INJECT_LEN : e);
            writeU2(newExceptionTable, dst + 4, h >= 0 ? h + INJECT_LEN : h);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }
        byte[] newAttributes = rewriteAttributesAt(etEnd, 0, codeLength, true);
        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 2, 2));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 64);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);
        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * 在方法的 HEAD 处插入：
     *   ldc_w <marker 字符串常量>
     *   invokestatic <recordOwner.recordName(recordDesc)>
     *
     * 插入后栈深净变化为 0（ldc 推入一项，invokestatic 消费一项），
     * 但峰值 +1，所以 max_stack 要加一。
     *
     * @return 新的 class 字节；找不到方法或没有 Code 属性时返回 null
     */
    public byte[] injectHead(String methodName, String methodDescriptor,
                             String marker, String recordOwner,
                             String recordName, String recordDesc) throws IOException {
        int stringIdx = addString(marker);
        int ownerIdx = addClass(recordOwner);
        int natIdx = addNameAndType(recordName, recordDesc);
        int methodIdx = addMethodRef(ownerIdx, natIdx);

        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];

        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        // 新的 code 数组：注入序列 + 原字节码
        byte[] newCode = new byte[INJECT_LEN + codeLength];
        newCode[0] = (byte) LDC_W;
        writeU2(newCode, 1, stringIdx);
        newCode[3] = (byte) INVOKESTATIC;
        writeU2(newCode, 4, methodIdx);
        newCode[6] = (byte) NOP;
        newCode[7] = (byte) NOP;
        System.arraycopy(body, codeStart, newCode, INJECT_LEN, codeLength);

        // exception_table：所有 pc 平移
        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;

        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        // 方法的其余 attributes（LineNumberTable / StackMapTable / LocalVariableTable / ...）
        byte[] newAttributes = rewriteAttributes(etEnd, codeLength);

        // 拼出新的 Code 属性内容
        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 1, 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        // attribute_length 位于 infoStart-4
        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 64);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);

        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * 和 injectHead 一样的插入位置，但序列里多带一个 this：
     *
     *   ldc_w marker
     *   aload_0
     *   invokestatic recordCall(String, Object)V
     *   nop
     *
     * 一共 7 字节，补一个 nop 凑成 8，保住"注入长度是 4 的倍数"这条规矩，
     * 于是 tableswitch / lookupswitch 的 padding 一个都不用重算。
     *
     * 代价：max_stack 要 +2（ldc 和 aload_0 各推一项），而且只能用在实例方法上。
     *
     * 为什么需要它：有些注入点必须拿到被调用的对象本身。比如
     * PackRepository.reload() 要往它自己的 sources 里塞一个 RepositorySource，
     * 光有一个常量字符串什么都做不了。
     */
    public byte[] injectHeadWithThis(String methodName, String methodDescriptor,
                                     String marker, String recordOwner,
                                     String recordName, String recordDesc) throws IOException {
        int stringIdx = addString(marker);
        int ownerIdx = addClass(recordOwner);
        int natIdx = addNameAndType(recordName, recordDesc);
        int methodIdx = addMethodRef(ownerIdx, natIdx);

        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];

        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        byte[] newCode = new byte[INJECT_LEN + codeLength];
        newCode[0] = (byte) LDC_W;
        writeU2(newCode, 1, stringIdx);
        newCode[3] = (byte) ALOAD_0;
        newCode[4] = (byte) INVOKESTATIC;
        writeU2(newCode, 5, methodIdx);
        newCode[7] = (byte) NOP;
        System.arraycopy(body, codeStart, newCode, INJECT_LEN, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;

        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributes(etEnd, codeLength);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 2, 2));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 64);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);

        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * HEAD 注入，把 this 和第一个参数一起传给钩子：
     *   ldc_w marker; aload_0; aload_1; invokestatic hook(String, Object, Object)
     *
     * 专给 Entity 的存读档用的：既要知道是哪个实体，又要拿到 ValueOutput/ValueInput。
     */
    public byte[] injectHeadWithThisAndArg(String methodName, String methodDescriptor,
                                           String marker, String recordOwner,
                                           String recordName, String recordDesc) throws IOException {
        int stringIdx = addString(marker);
        int ownerIdx = addClass(recordOwner);
        int natIdx = addNameAndType(recordName, recordDesc);
        int methodIdx = addMethodRef(ownerIdx, natIdx);

        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];

        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        byte[] newCode = new byte[INJECT_LEN + codeLength];
        newCode[0] = (byte) LDC_W;
        writeU2(newCode, 1, stringIdx);
        newCode[3] = (byte) ALOAD_0;
        newCode[4] = (byte) 0x2B;              // aload_1
        newCode[5] = (byte) INVOKESTATIC;
        writeU2(newCode, 6, methodIdx);
        System.arraycopy(body, codeStart, newCode, INJECT_LEN, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;

        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + INJECT_LEN);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributes(etEnd, codeLength);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 3, 3));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 64);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);

        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * 在方法最后一条 return 之前插入 8 字节序列。
     *
     * 和 injectHead 的区别全在平移上：插点不在 0，所以只有"跨过插点"的偏移才要动。
     * 又因为插点贴着方法末尾，所有栈帧都在它前面 —— StackMapTable 一个字节都不用改。
     *
     * 从"只支持 RETURN"放开到全部 return 指令（IRETURN / LRETURN / FRETURN /
     * DRETURN / ARETURN）：注入序列本身不碰栈，返回值原样留在栈顶给 return 用。
     * 前提是这条 return 就是方法的最后一条指令 —— 多条 return 的方法由调用方
     * 用 returnCount() 先判断，不在这一层硬改。
     *
     * @return 新的 class 字节；方法不存在、或结尾不是 return 时返回 null
     */
    public byte[] injectTail(String methodName, String methodDescriptor,
                             String marker, String recordOwner,
                             String recordName, String recordDesc) throws IOException {
        return injectTailInternal(methodName, methodDescriptor, marker,
                recordOwner, recordName, recordDesc, false);
    }

    /** 和 injectTail 一样，但注入序列多一个 aload_0，把目标对象自己传给钩子。 */
    public byte[] injectTailWithThis(String methodName, String methodDescriptor,
                                     String marker, String recordOwner,
                                     String recordName, String recordDesc) throws IOException {
        return injectTailInternal(methodName, methodDescriptor, marker,
                recordOwner, recordName, recordDesc, true);
    }

    private byte[] injectTailInternal(String methodName, String methodDescriptor,
                                      String marker, String recordOwner,
                                      String recordName, String recordDesc,
                                      boolean withThis) throws IOException {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        int last = body[codeStart + codeLength - 1] & 0xFF;
        if (last < 0xAC || last > 0xB1) {
            return null;
        }
        int insertPos = codeLength - 1;

        int stringIdx = addString(marker);
        int ownerIdx = addClass(recordOwner);
        int natIdx = addNameAndType(recordName, recordDesc);
        int methodIdx = addMethodRef(ownerIdx, natIdx);

        byte[] newCode = new byte[codeLength + INJECT_LEN];
        System.arraycopy(body, codeStart, newCode, 0, insertPos);
        newCode[insertPos] = (byte) LDC_W;
        writeU2(newCode, insertPos + 1, stringIdx);
        int q = insertPos + 3;
        if (withThis) {
            newCode[q++] = (byte) ALOAD_0;
        }
        newCode[q] = (byte) INVOKESTATIC;
        writeU2(newCode, q + 1, methodIdx);
        q += 3;
        while (q < newCode.length - 1) {
            newCode[q++] = (byte) NOP;
        }
        // 原来的 return 指令顺延到最后，opcode 不变
        newCode[newCode.length - 1] = (byte) last;

        // exception_table：只有 >= insertPos 的 pc 需要后移
        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;

        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            int s = u2(body, src);
            int e = u2(body, src + 2);
            int h = u2(body, src + 4);
            writeU2(newExceptionTable, dst, s >= insertPos ? s + INJECT_LEN : s);
            writeU2(newExceptionTable, dst + 2, e >= insertPos ? e + INJECT_LEN : e);
            writeU2(newExceptionTable, dst + 4, h >= insertPos ? h + INJECT_LEN : h);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesAt(etEnd, insertPos, codeLength, false);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + (withThis ? 2 : 1), 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 64);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);

        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * 在**任意多个指令边界**插同一段钩子（8 字节，4 的倍数）。
     *
     * 这是 @At("RETURN") 覆盖多条 return、以及 @At("INVOKE") 插在调用前的地基。
     * 比"只在头/尾插"多出来的活：
     *   · 所有相对跳转（if/goto/jsr、tableswitch/lookupswitch）的偏移要重算；
     *   · exception_table 的 start/end/handler 要按"插点前/后"重新映射；
     *   · LineNumberTable、StackMapTable 的 pc/offset_delta 也要映射 ——
     *     后者是相对量，必须先把每帧还原成绝对偏移，再重新做差。
     *
     * 为什么插 8 字节：switch 的 padding 依赖指令偏移 % 4，8 是 4 的倍数，
     * 所以 padding 一个都不用动，switch 自身内部布局可以整块平移。
     *
     * @param offsets 原方法内的指令偏移，调用方保证都是指令起点，按升序排好
     */
    public byte[] injectAtOffsets(String methodName, String methodDescriptor,
                                  int[] offsets, String marker, String recordOwner,
                                  String recordName, String recordDesc,
                                  boolean withThis) throws IOException {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        int[] sorted = Arrays.copyOf(offsets, offsets.length);
        Arrays.sort(sorted);
        if (sorted.length == 0 || sorted[0] < 0 || sorted[sorted.length - 1] >= codeLength) {
            return null;
        }

        int stringIdx = addString(marker);
        int methodIdx = addMethodRef(addClass(recordOwner), addNameAndType(recordName, recordDesc));

        ByteArrayOutputStream nc = new ByteArrayOutputStream(codeLength + sorted.length * INJECT_LEN);
        int cursor = 0;
        for (int off : sorted) {
            if (off < cursor) {
                continue;                                  // 重复/落在上一段里的插点
            }
            nc.write(body, codeStart + cursor, off - cursor);
            byte[] seq = new byte[INJECT_LEN];
            seq[0] = (byte) LDC_W;
            writeU2(seq, 1, stringIdx);
            int q = 3;
            if (withThis) {
                seq[q++] = (byte) ALOAD_0;
            }
            seq[q] = (byte) INVOKESTATIC;
            writeU2(seq, q + 1, methodIdx);
            nc.write(seq, 0, INJECT_LEN);
            cursor = off;
        }
        nc.write(body, codeStart + cursor, codeLength - cursor);
        byte[] newCode = nc.toByteArray();

        fixBranches(newCode, codeStart, codeLength, sorted);

        // exception_table：start/handler 用"含插点"映射，end 用"不含"映射
        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, shiftTarget(u2(body, src), sorted));
            writeU2(newExceptionTable, dst + 2, shiftEnd(u2(body, src + 2), sorted));
            writeU2(newExceptionTable, dst + 4, shiftTarget(u2(body, src + 4), sorted));
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesMulti(etEnd, sorted, oldCodeLength(codeLength));

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + (withThis ? 2 : 1), 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + 128);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);

        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    private int oldCodeLength(int codeLength) {
        return codeLength;
    }

    /** old pc -> new pc；插点本身也算"在它之前"，即 offset >= 插点的都后移。 */
    private int shiftPos(int p, int[] offs) {
        int add = 0;
        for (int o : offs) {
            if (o <= p) {
                add += INJECT_LEN;
            }
        }
        return p + add;
    }

    /**
     * 跳转目标 / 帧位置映射：插在 X 之前的钩子，**本身就是 X 处的新入口**，
     * 所以原本指向 X 的分支应该落在钩子上（X 不动），而不是跳过钩子。
     * 这就是它和 shiftPos（指令自身后移，用 <=）的唯一区别。
     */
    private int shiftTarget(int p, int[] offs) {
        int add = 0;
        for (int o : offs) {
            if (o < p) {
                add += INJECT_LEN;
            }
        }
        return p + add;
    }

    /** 区间末尾是开区间：正好等于插点时插入序列在其外，不后移。 */
    private int shiftEnd(int p, int[] offs) {
        int add = 0;
        for (int o : offs) {
            if (o < p) {
                add += INJECT_LEN;
            }
        }
        return p + add;
    }

    /**
     * 把所有相对跳转的目标改到新位置。
     *
     * 关键点：分支指令**自己**也随之前的插点后移，所以相对量的变化是
     * {@code (target' - here')}，不是简单加一个常数。switch 的 padding
     * 因为插点是 4 的倍数而保持不变。
     */
    private void fixBranches(byte[] newCode, int codeStart, int codeLength, int[] offs)
            throws IOException {
        int p = codeStart;
        int end = codeStart + codeLength;
        while (p < end) {
            int op = body[p] & 0xFF;
            int size = instructionLength(p, codeStart, codeLength);
            if (size <= 0) {
                return;
            }
            int here = p - codeStart;
            int newHere = shiftPos(here, offs);
            if ((op >= 0x99 && op <= 0xA8) || op == 0xC6 || op == 0xC7) {
                int target = here + s2(body, p + 1);
                int rel = shiftTarget(target, offs) - newHere;
                if (rel < Short.MIN_VALUE || rel > Short.MAX_VALUE) {
                    throw new IOException("分支超出 16 位范围: " + here + " -> " + target);
                }
                writeU2(newCode, newHere + 1, rel & 0xFFFF);
            } else if (op == 0xC8 || op == 0xC9) {
                int target = here + s4(body, p + 1);
                int rel = shiftTarget(target, offs) - newHere;
                newCode[newHere + 1] = (byte) (rel >>> 24);
                newCode[newHere + 2] = (byte) (rel >>> 16);
                newCode[newHere + 3] = (byte) (rel >>> 8);
                newCode[newHere + 4] = (byte) rel;
            } else if (op == 0xAA || op == 0xAB) {          // tableswitch / lookupswitch
                int pad = (4 - ((here + 1) % 4)) % 4;
                int base = p + 1 + pad;
                int newBase = newHere + 1 + pad;           // 插点是 8 的倍数，padding 不变
                int defaultTarget = here + s4(body, base);
                int newDefault = shiftTarget(defaultTarget, offs) - newHere;
                putS4(newCode, newBase, newDefault);
                if (op == 0xAA) {
                    int low = s4(body, base + 4);
                    int high = s4(body, base + 8);
                    int n = high - low + 1;
                    for (int i = 0; i < n; i++) {
                        int oldTarget = here + s4(body, base + 12 + i * 4);
                        putS4(newCode, newBase + 12 + i * 4,
                                shiftTarget(oldTarget, offs) - newHere);
                    }
                } else {
                    int n = s4(body, base + 4);
                    for (int i = 0; i < n; i++) {
                        int oldTarget = here + s4(body, base + 12 + i * 8);
                        putS4(newCode, newBase + 12 + i * 8,
                                shiftTarget(oldTarget, offs) - newHere);
                    }
                }
            }
            p += size;
        }
    }

    private static void putS4(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }

    private static int s2(byte[] b, int p) {
        return (short) (((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF));
    }

    /** 多插点的属性重写：丢 LocalVariable*，修 LineNumberTable 与 StackMapTable。 */
    private byte[] rewriteAttributesMulti(int start, int[] offs, int codeLength)
            throws IOException {
        int attrCount = u2(body, start);
        int keep = 0;
        int scan = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, scan);
            int len = u4(body, scan + 2);
            String name = utf8(nameIdx);
            if (!"LocalVariableTable".equals(name) && !"LocalVariableTypeTable".equals(name)) {
                keep++;
            }
            scan += 6 + len;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(keep);

        int q = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, q);
            int len = u4(body, q + 2);
            int infoStart = q + 6;
            String name = utf8(nameIdx);
            if ("LineNumberTable".equals(name)) {
                byte[] fixed = shiftLineNumbersMulti(infoStart, len, offs);
                d.writeShort(nameIdx);
                d.writeInt(fixed.length);
                d.write(fixed);
            } else if ("StackMapTable".equals(name)) {
                byte[] fixed = remapStackMapMulti(infoStart, len, offs);
                d.writeShort(nameIdx);
                d.writeInt(fixed.length);
                d.write(fixed);
            } else if ("LocalVariableTable".equals(name)
                    || "LocalVariableTypeTable".equals(name)) {
                // 丢掉：code_length 变长后这些调试属性会触发
                // Illegal local variable table length，收益不值得风险。
            } else {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(body, infoStart, len);
            }
            q = infoStart + len;
        }
        d.flush();
        return out.toByteArray();
    }

    private byte[] shiftLineNumbersMulti(int start, int len, int[] offs) {
        byte[] out = new byte[len];
        int count = u2(body, start);
        writeU2(out, 0, count);
        for (int i = 0; i < count; i++) {
            int src = start + 2 + i * 4;
            int dst = 2 + i * 4;
            writeU2(out, dst, shiftTarget(u2(body, src), offs));
            writeU2(out, dst + 2, u2(body, src + 2));
        }
        return out;
    }

    /**
     * StackMapTable 的多插点重映射。
     *
     * offset_delta 是相对上一帧的增量，插点会让某些帧的绝对偏移变化不等，
     * 所以先把每帧还原成绝对偏移，映射后再做差。帧的"形状"保留：
     * same / same_locals_1 / chop / append / full 各自按原类型重新编码，
     * 一字节形式装不下新 delta 时升级成 _extended 形式。
     */
    private byte[] remapStackMapMulti(int start, int len, int[] offs) throws IOException {
        int count = u2(body, start);
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 32);
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(count);

        int p = start + 2;
        int oldAbs = 0;
        int newPrev = 0;
        for (int i = 0; i < count; i++) {
            int frameType = body[p] & 0xFF;
            p++;

            int delta;
            int kind;                    // 0 same, 1 same1, 2 chop, 3 append, 4 full
            int chopK = 0;
            int appendK = 0;
            if (frameType <= 63) {
                delta = frameType;
                kind = 0;
            } else if (frameType <= 127) {
                delta = frameType - 64;
                kind = 1;
            } else if (frameType == 247) {
                delta = u2(body, p);
                p += 2;
                kind = 1;
            } else if (frameType >= 248 && frameType <= 250) {
                delta = u2(body, p);
                p += 2;
                kind = 2;
                chopK = 251 - frameType;
            } else if (frameType == 251) {
                delta = u2(body, p);
                p += 2;
                kind = 0;
            } else if (frameType >= 252 && frameType <= 254) {
                delta = u2(body, p);
                p += 2;
                kind = 3;
                appendK = frameType - 251;
            } else {
                delta = u2(body, p);
                p += 2;
                kind = 4;
            }

            // 先把 payload 抄进临时流（verification type 里的 uninitialized offset 也要移）
            ByteArrayOutputStream payload = new ByteArrayOutputStream();
            DataOutputStream pd = new DataOutputStream(payload);
            if (kind == 1) {
                p = writeVerificationType(pd, p, offs);
            } else if (kind == 3) {
                for (int k = 0; k < appendK; k++) {
                    p = writeVerificationType(pd, p, offs);
                }
            } else if (kind == 4) {
                int locals = u2(body, p);
                pd.writeShort(locals);
                p += 2;
                for (int k = 0; k < locals; k++) {
                    p = writeVerificationType(pd, p, offs);
                }
                int stack = u2(body, p);
                pd.writeShort(stack);
                p += 2;
                for (int k = 0; k < stack; k++) {
                    p = writeVerificationType(pd, p, offs);
                }
            }
            pd.flush();
            byte[] extra = payload.toByteArray();

            // JVM 的帧偏移规则：第一帧的 delta 就是绝对偏移；之后的帧
            // offset = 上一帧 + offset_delta + 1。这个 "+1" 漏了就会把帧
            // 摆到分支目标的下一字节，表现为 StackMapTable error: bad offset。
            if (i == 0) {
                oldAbs = delta;
            } else {
                oldAbs = oldAbs + delta + 1;
            }
            int newAbs = shiftTarget(oldAbs, offs);
            int newDelta = (i == 0) ? newAbs : (newAbs - newPrev - 1);
            newPrev = newAbs;

            if (kind == 0) {
                if (newDelta <= 63) {
                    d.writeByte(newDelta);
                } else {
                    d.writeByte(251);
                    d.writeShort(newDelta);
                }
            } else if (kind == 1) {
                if (newDelta <= 63) {
                    d.writeByte(64 + newDelta);
                } else {
                    d.writeByte(247);
                    d.writeShort(newDelta);
                }
                d.write(extra);
            } else if (kind == 2) {
                d.writeByte(251 - chopK);
                d.writeShort(newDelta);
            } else if (kind == 3) {
                d.writeByte(252 + appendK - 1);
                d.writeShort(newDelta);
                d.write(extra);
            } else {
                d.writeByte(255);
                d.writeShort(newDelta);
                d.write(extra);
            }
        }
        d.flush();
        return out.toByteArray();
    }

    /** 复制 verification_type_info，tag 8 的 offset 按插点平移。 */
    private int writeVerificationType(DataOutputStream d, int p, int[] offs)
            throws IOException {
        int tag = body[p] & 0xFF;
        d.writeByte(tag);
        if (tag == 7) {
            d.writeShort(u2(body, p + 1));
            return p + 3;
        }
        if (tag == 8) {
            d.writeShort(shiftPos(u2(body, p + 1), offs));
            return p + 3;
        }
        return p + 1;
    }

    /** 找到目标方法的 Code 属性 info 区间 [start, end)。 */
    private int[] locateCode(String name, String descriptor) {
        int p = 6;                                   // access_flags + this_class + super_class
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;

        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }

        int methodCount = u2(body, p);
        p += 2;
        for (int i = 0; i < methodCount; i++) {
            int nameIdx = u2(body, p + 2);
            int descIdx = u2(body, p + 4);
            int attrCountPos = p + 6;
            int q = attrCountPos + 2;
            boolean hit = name.equals(utf8(nameIdx)) && descriptor.equals(utf8(descIdx));
            int attrCount = u2(body, attrCountPos);
            for (int j = 0; j < attrCount; j++) {
                int attrNameIdx = u2(body, q);
                int attrLen = u4(body, q + 2);
                int infoStart = q + 6;
                int infoEnd = infoStart + attrLen;
                if (hit && "Code".equals(utf8(attrNameIdx))) {
                    return new int[]{infoStart, infoEnd};
                }
                q = infoEnd;
            }
            p = q;
        }
        return null;
    }

    /**
     * 列出所有方法：[name, descriptor, accessFlags]。
     * 用来挑注入靶子，或者统计。
     */
    public List<String[]> methods() {
        List<String[]> out = new ArrayList<>();
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;

        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }

        int methodCount = u2(body, p);
        p += 2;
        for (int i = 0; i < methodCount; i++) {
            int flags = u2(body, p);
            String name = utf8(u2(body, p + 2));
            String desc = utf8(u2(body, p + 4));
            out.add(new String[]{name, desc, String.valueOf(flags)});
            p = skipMember(p);
        }
        return out;
    }

    private int skipMember(int p) {
        int attrCount = u2(body, p + 6);
        int q = p + 8;
        for (int i = 0; i < attrCount; i++) {
            int len = u4(body, q + 2);
            q = q + 6 + len;
        }
        return q;
    }

    /**
     * 指令级遍历：返回每一条指令的 {方法内偏移, opcode, 长度}。
     *
     * 为什么要有它：RETURN 注入要知道"这个方法有几个 return"，@Shadow 的字段
     * 访问改写要知道每条指令在哪。以前只需要在头/尾插一段，用不着解码整个方法。
     *
     * 只做"能够安全走到下一条"的最小解码：定长指令查表，tableswitch/lookupswitch
     * 按对齐规则算长度，wide 单独处理。遇到未知 opcode 就停下 —— 宁可少改，
     * 不要在字节码里瞎猜。
     */
    public List<int[]> instructions(String methodName, String methodDescriptor) {
        List<int[]> out = new ArrayList<>();
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return out;
        }
        int infoStart = code[0];
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;
        int p = codeStart;
        int end = codeStart + codeLength;
        while (p < end) {
            int op = body[p] & 0xFF;
            int size = instructionLength(p, codeStart, codeLength);
            if (size <= 0) {
                break;
            }
            out.add(new int[]{p - codeStart, op, size});
            p += size;
        }
        return out;
    }

    /**
     * 把方法里的一个 bipush 常量改成另一个值。用于把 TF 的 33x33 落点扫描
     * 缩到目标区块附近，同时保留原方法的其余分支和 fallback。
     */
    public boolean patchBipush(String methodName, String methodDescriptor,
                               int oldValue, int newValue) {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return false;
        }
        int infoStart = code[0];
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;
        int p = codeStart;
        int end = codeStart + codeLength;
        while (p < end) {
            int op = body[p] & 0xFF;
            int size = instructionLength(p, codeStart, codeLength);
            if (size <= 0) {
                return false;
            }
            if (op == 0x10 && size == 2 && (body[p + 1] & 0xFF) == oldValue) {
                body[p + 1] = (byte) newValue;
                return true;
            }
            p += size;
        }
        return false;
    }

    /** 方法里 return 类指令的条数（RETURN / IRETURN / LRETURN / FRETURN / DRETURN / ARETURN）。 */
    public int returnCount(String methodName, String methodDescriptor) {
        int n = 0;
        for (int[] ins : instructions(methodName, methodDescriptor)) {
            if (ins[1] >= 0xAC && ins[1] <= 0xB1) {
                n++;
            }
        }
        return n;
    }

    /**
     * @Redirect 用的静态桥：在**被注入的类自己身上**追加一个 static 方法，
     * 描述符和原调用一模一样（receiver + 原参数 + 原返回值）。
     * 方法体把参数逐个装箱成 Object[]，交给
     * {@code Hook.redirectArgs(marker, receiver, args)}，再把返回值拆箱。
     *
     * 为什么桥必须和原调用同描述符：调用点那条 invoke 只有 3 字节，直接换成
     * `invokestatic 桥` 就完事，偏移一个都不用动。参数打包的活全在桥里做。
     *
     * 为什么不直接调 mixin 实例方法：它在另一个类里，调用点的栈上只有
     * receiver 和参数，变不出 mixin 实例；Hook 那张 marker 表才是桥。
     *
     * @param targetDesc 原调用的完整描述符，例如 "(II)I"
     */
    public String addRedirectBridge(String marker, String targetOwner, String targetDesc) {
        String name = "mcbridge$redirect$" + nextBridgeIndex();
        String args = targetDesc.substring(1, targetDesc.indexOf(')'));
        String retDesc = targetDesc.substring(targetDesc.indexOf(')') + 1);
        String desc = "(L" + targetOwner + ";" + args + ")" + retDesc;

        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(desc);
        int codeAttrIdx = addUtf8("Code");
        int markerIdx = addString(marker);
        int hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType("redirectArgs",
                        "(Ljava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)Ljava/lang/Object;"));

        List<String> argTypes = descriptorTypes(args);

        try {
            ByteArrayOutputStream code = new ByteArrayOutputStream();
            DataOutputStream c = new DataOutputStream(code);
            c.writeByte(0x13);                        // ldc_w marker
            c.writeShort(markerIdx);
            c.writeByte(ALOAD_0);                     // receiver
            pushInt(c, argTypes.size());
            c.writeByte(0xBD);                        // anewarray java/lang/Object
            c.writeShort(addClass("java/lang/Object"));

            int slot = 1;
            for (int i = 0; i < argTypes.size(); i++) {
                String t = argTypes.get(i);
                c.writeByte(0x59);                    // dup（数组）
                pushInt(c, i);
                switch (t.charAt(0)) {
                    case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                    case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                    case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                    case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                    case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                    case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                    case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                    case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                    default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
                }
                c.writeByte(0x53);                    // aastore
            }
            c.writeByte(INVOKESTATIC);
            c.writeShort(hookRef);

            char r = retDesc.charAt(0);
            if (r == 'V') {
                c.writeByte(0x57);                    // pop
                c.writeByte(RETURN);
            } else if (r == 'L' || r == '[') {
                c.writeByte(0xC0);                    // checkcast 到真实返回类型
                c.writeShort(addClass(retDesc.startsWith("[") ? retDesc : retDesc.substring(1, retDesc.length() - 1)));
                c.writeByte(0xB0);                    // areturn
            } else {
                String wrapper;
                String unbox;
                int op;
                switch (r) {
                    case 'J' -> { wrapper = "java/lang/Long"; unbox = "longValue"; op = 0xAD; }
                    case 'F' -> { wrapper = "java/lang/Float"; unbox = "floatValue"; op = 0xAE; }
                    case 'D' -> { wrapper = "java/lang/Double"; unbox = "doubleValue"; op = 0xAF; }
                    case 'Z' -> { wrapper = "java/lang/Boolean"; unbox = "booleanValue"; op = 0xAC; }
                    case 'B' -> { wrapper = "java/lang/Byte"; unbox = "byteValue"; op = 0xAC; }
                    case 'C' -> { wrapper = "java/lang/Character"; unbox = "charValue"; op = 0xAC; }
                    case 'S' -> { wrapper = "java/lang/Short"; unbox = "shortValue"; op = 0xAC; }
                    default -> { wrapper = "java/lang/Integer"; unbox = "intValue"; op = 0xAC; }
                }
                c.writeByte(0xC0);                    // checkcast 包装类
                c.writeShort(addClass(wrapper));
                c.writeByte(0xB6);                    // invokevirtual wrapper.xxxValue()
                c.writeShort(addMethodRef(addClass(wrapper), addNameAndType(unbox, "()" + r)));
                c.writeByte(op);
            }

            ByteArrayOutputStream m = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(m);
            d.writeShort(0x0009);                    // public static
            d.writeShort(nameIdx);
            d.writeShort(descIdx);
            d.writeShort(1);
            d.writeShort(codeAttrIdx);
            byte[] body = code.toByteArray();
            d.writeInt(2 + 2 + 4 + body.length + 2 + 2);
            d.writeShort(8);                         // 保守的 max_stack
            d.writeShort(1 + localSlots(args));       // receiver + 参数槽位
            d.writeInt(body.length);
            d.write(body);
            d.writeShort(0);
            d.writeShort(0);
            appendMethod(m.toByteArray());
            return name;
        } catch (IOException e) {
            throw new IllegalStateException("追加 @Redirect 桥失败", e);
        }
    }

    public String addStaticRedirectBridge(String marker, String targetDesc) {
        String name = "mcbridge$redirect$" + nextBridgeIndex();
        String args = targetDesc.substring(1, targetDesc.indexOf(')'));
        String retDesc = targetDesc.substring(targetDesc.indexOf(')') + 1);
        String desc = "(" + args + ")" + retDesc;

        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(desc);
        int codeAttrIdx = addUtf8("Code");
        int markerIdx = addString(marker);
        int hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType("redirectStaticArgs",
                        "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));

        List<String> argTypes = descriptorTypes(args);

        try {
            ByteArrayOutputStream code = new ByteArrayOutputStream();
            DataOutputStream c = new DataOutputStream(code);
            c.writeByte(0x13);                        // ldc_w marker
            c.writeShort(markerIdx);
            pushInt(c, argTypes.size());
            c.writeByte(0xBD);                        // anewarray java/lang/Object
            c.writeShort(addClass("java/lang/Object"));

            int slot = 0;
            for (int i = 0; i < argTypes.size(); i++) {
                String t = argTypes.get(i);
                c.writeByte(0x59);                    // dup（数组）
                pushInt(c, i);
                switch (t.charAt(0)) {
                    case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                    case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                    case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                    case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                    case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                    case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                    case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                    case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                    default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
                }
                c.writeByte(0x53);                    // aastore
            }
            c.writeByte(INVOKESTATIC);
            c.writeShort(hookRef);
            emitReturn(c, retDesc);

            ByteArrayOutputStream m = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(m);
            d.writeShort(0x0009);                    // public static
            d.writeShort(nameIdx);
            d.writeShort(descIdx);
            d.writeShort(1);
            d.writeShort(codeAttrIdx);
            byte[] body = code.toByteArray();
            d.writeInt(2 + 2 + 4 + body.length + 2 + 2);
            d.writeShort(8);
            d.writeShort(localSlots(args));           // 无 receiver
            d.writeInt(body.length);
            d.write(body);
            d.writeShort(0);
            d.writeShort(0);
            appendMethod(m.toByteArray());
            return name;
        } catch (IOException e) {
            throw new IllegalStateException("追加静态 @Redirect 桥失败", e);
        }
    }

    /** 原方法直接返回后，按返回类型发一条 xreturn（不拆箱、不 checkcast）。 */
    private static void emitRawReturn(DataOutputStream c, String retDesc) throws IOException {
        switch (retDesc.charAt(0)) {
            case 'V' -> c.writeByte(RETURN);
            case 'J' -> c.writeByte(0xAD);
            case 'F' -> c.writeByte(0xAE);
            case 'D' -> c.writeByte(0xAF);
            case 'L', '[' -> c.writeByte(0xB0);
            default -> c.writeByte(0xAC);
        }
    }

    private void emitReturn(DataOutputStream c, String retDesc) throws IOException {
        char r = retDesc.charAt(0);
        if (r == 'V') {
            c.writeByte(0x57);                    // pop
            c.writeByte(RETURN);
        } else if (r == 'L' || r == '[') {
            c.writeByte(0xC0);                    // checkcast 到真实返回类型
            c.writeShort(addClass(retDesc.startsWith("[") ? retDesc : retDesc.substring(1, retDesc.length() - 1)));
            c.writeByte(0xB0);                    // areturn
        } else {
            String wrapper;
            String unbox;
            int op;
            switch (r) {
                case 'J' -> { wrapper = "java/lang/Long"; unbox = "longValue"; op = 0xAD; }
                case 'F' -> { wrapper = "java/lang/Float"; unbox = "floatValue"; op = 0xAE; }
                case 'D' -> { wrapper = "java/lang/Double"; unbox = "doubleValue"; op = 0xAF; }
                case 'Z' -> { wrapper = "java/lang/Boolean"; unbox = "booleanValue"; op = 0xAC; }
                case 'B' -> { wrapper = "java/lang/Byte"; unbox = "byteValue"; op = 0xAC; }
                case 'C' -> { wrapper = "java/lang/Character"; unbox = "charValue"; op = 0xAC; }
                case 'S' -> { wrapper = "java/lang/Short"; unbox = "shortValue"; op = 0xAC; }
                default -> { wrapper = "java/lang/Integer"; unbox = "intValue"; op = 0xAC; }
            }
            c.writeByte(0xC0);                    // checkcast 包装类
            c.writeShort(addClass(wrapper));
            c.writeByte(0xB6);                    // invokevirtual wrapper.xxxValue()
            c.writeShort(addMethodRef(addClass(wrapper), addNameAndType(unbox, "()" + r)));
            c.writeByte(op);
        }
    }

    /** 目标方法里是否存在对 owner.name(desc) 的 invokestatic 调用。 */
    public boolean hasStaticInvoke(String methodName, String methodDesc,
                                   String owner, String name, String desc) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return false;
        }
        int codeStart = code[0] + 8;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xB8) {
                continue;
            }
            String[] ref = methodRef(u2(body, codeStart + ins[0] + 1));
            if (ref != null && owner.equals(ref[0]) && name.equals(ref[1]) && desc.equals(ref[2])) {
                return true;
            }
        }
        return false;
    }

    /**
     * 带参 @ModifyArg：桥先装箱参数、让 Hook 改掉其中一个，再原样调用目标方法。
     * 调用点仍然只是"换一条 invoke"，字节数不变。
     */
    public String addModifyArgBridge(String marker, String targetOwner,
                                     String targetName, String targetDesc,
                                     int argIndex, boolean staticTarget) {
        String name = "mcbridge$modify$" + nextBridgeIndex();
        String args = targetDesc.substring(1, targetDesc.indexOf(')'));
        String retDesc = targetDesc.substring(targetDesc.indexOf(')') + 1);
        String desc = staticTarget
                ? "(" + args + ")" + retDesc
                : "(L" + targetOwner + ";" + args + ")" + retDesc;
        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(desc);
        int codeAttrIdx = addUtf8("Code");
        int markerIdx = addString(marker);
        int modifyRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType("modifyArg",
                        "(Ljava/lang/String;[Ljava/lang/Object;I)Ljava/lang/Object;"));
        int originalRef = addMethodRefFor(targetOwner, targetName, targetDesc);

        List<String> argTypes = descriptorTypes(args);
        int argSlots = localSlots(args);
        int receiverSlots = staticTarget ? 0 : 1;
        int arrSlot = receiverSlots + argSlots;
        int modSlot = arrSlot + 1;

        try {
            ByteArrayOutputStream code = new ByteArrayOutputStream();
            DataOutputStream c = new DataOutputStream(code);
            // Object[] arr = new Object[n]
            pushInt(c, argTypes.size());
            c.writeByte(0xBD);
            c.writeShort(addClass("java/lang/Object"));
            astore(c, arrSlot);

            int slot = receiverSlots;
            for (int i = 0; i < argTypes.size(); i++) {
                String t = argTypes.get(i);
                c.writeByte(0x19);
                c.writeByte(arrSlot);
                pushInt(c, i);
                switch (t.charAt(0)) {
                    case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                    case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                    case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                    case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                    case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                    case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                    case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                    case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                    default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
                }
                c.writeByte(0x53);                    // aastore
            }

            // Object modified = Hook.modifyArg(marker, arr, index);
            c.writeByte(0x13);
            c.writeShort(markerIdx);
            c.writeByte(0x19);
            c.writeByte(arrSlot);
            pushInt(c, argIndex);
            c.writeByte(INVOKESTATIC);
            c.writeShort(modifyRef);
            astore(c, modSlot);
            // arr[index] = modified
            c.writeByte(0x19);
            c.writeByte(arrSlot);
            pushInt(c, argIndex);
            c.writeByte(0x19);
            c.writeByte(modSlot);
            c.writeByte(0x53);

            // 原样调用目标：receiver + 从数组里拆箱的每个参数
            if (!staticTarget) {
                c.writeByte(ALOAD_0);
            }
            for (int i = 0; i < argTypes.size(); i++) {
                String t = argTypes.get(i);
                c.writeByte(0x19);
                c.writeByte(arrSlot);
                pushInt(c, i);
                c.writeByte(0x32);                    // aaload
                if (t.startsWith("L") || t.startsWith("[")) {
                    c.writeByte(0xC0);
                    c.writeShort(addClass(t.startsWith("[") ? t : t.substring(1, t.length() - 1)));
                } else {
                    String wrapper;
                    String unbox;
                    switch (t.charAt(0)) {
                        case 'J' -> { wrapper = "java/lang/Long"; unbox = "longValue"; }
                        case 'F' -> { wrapper = "java/lang/Float"; unbox = "floatValue"; }
                        case 'D' -> { wrapper = "java/lang/Double"; unbox = "doubleValue"; }
                        case 'Z' -> { wrapper = "java/lang/Boolean"; unbox = "booleanValue"; }
                        case 'B' -> { wrapper = "java/lang/Byte"; unbox = "byteValue"; }
                        case 'C' -> { wrapper = "java/lang/Character"; unbox = "charValue"; }
                        case 'S' -> { wrapper = "java/lang/Short"; unbox = "shortValue"; }
                        default -> { wrapper = "java/lang/Integer"; unbox = "intValue"; }
                    }
                    c.writeByte(0xC0);
                    c.writeShort(addClass(wrapper));
                    c.writeByte(0xB6);
                    c.writeShort(addMethodRef(addClass(wrapper), addNameAndType(unbox, "()" + t)));
                }
            }
            c.writeByte(staticTarget ? INVOKESTATIC : (ownerIsInterface(targetOwner) ? 0xB9 : 0xB6));
            c.writeShort(originalRef);
            if (!staticTarget && ownerIsInterface(targetOwner)) {
                c.writeByte(argSlots + 1);            // invokeinterface 的 count（含 receiver）
                c.writeByte(0);
            }
            emitRawReturn(c, retDesc);

            ByteArrayOutputStream m = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(m);
            d.writeShort(0x0009);
            d.writeShort(nameIdx);
            d.writeShort(descIdx);
            d.writeShort(1);
            d.writeShort(codeAttrIdx);
            byte[] body = code.toByteArray();
            d.writeInt(2 + 2 + 4 + body.length + 2 + 2);
            d.writeShort(12);
            d.writeShort(modSlot + 1);
            d.writeInt(body.length);
            d.write(body);
            d.writeShort(0);
            d.writeShort(0);
            appendMethod(m.toByteArray());
            return name;
        } catch (IOException e) {
            throw new IllegalStateException("追加 @ModifyArg 桥失败", e);
        }
    }

    private static void astore(DataOutputStream c, int slot) throws IOException {
        if (slot <= 3) {
            c.writeByte(0x4B + slot);                 // astore_0..3
        } else {
            c.writeByte(0x3A);
            c.writeByte(slot);
        }
    }

    private static void pushInt(DataOutputStream c, int v) throws IOException {
        if (v <= 5) {
            c.writeByte(0x03 + v);                   // iconst_0..5
        } else if (v <= 127) {
            c.writeByte(0x10);                       // bipush
            c.writeByte(v);
        } else {
            c.writeByte(0x11);                       // sipush
            c.writeShort(v);
        }
    }

    private void box(DataOutputStream c, String wrapper, String desc) throws IOException {
        c.writeByte(INVOKESTATIC);
        c.writeShort(addMethodRef(addClass(wrapper), addNameAndType("valueOf", desc)));
    }

    /** 描述符里的参数类型列表（数组按整体算一项）。 */
    private static List<String> descriptorTypes(String args) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < args.length()) {
            int start = i;
            while (args.charAt(i) == '[') {
                i++;
            }
            if (args.charAt(i) == 'L') {
                i = args.indexOf(';', i) + 1;
            } else {
                i++;
            }
            out.add(args.substring(start, i));
        }
        return out;
    }

    private static int localSlots(String args) {
        int slots = 0;
        for (String t : descriptorTypes(args)) {
            slots += (t.charAt(0) == 'J' || t.charAt(0) == 'D') ? 2 : 1;
        }
        return slots;
    }

    /** 目标方法里所有匹配 {@code owner.name(desc)} 的 invoke 指令偏移（@At("INVOKE") 用）。 */
    public List<Integer> invokeOffsets(String methodName, String methodDesc,
                                       String owner, String name, String desc) {
        List<Integer> out = new ArrayList<>();
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return out;
        }
        int codeStart = code[0] + 8;
        for (int[] ins : instructions(methodName, methodDesc)) {
            int op = ins[1];
            if (op != 0xB6 && op != 0xB7 && op != 0xB8 && op != 0xB9) {
                continue;
            }
            String[] ref = methodRef(u2(body, codeStart + ins[0] + 1));
            if (ref != null && owner.equals(ref[0]) && name.equals(ref[1]) && desc.equals(ref[2])) {
                out.add(ins[0]);
            }
        }
        return out;
    }

    /**
     * 把目标方法里对 {@code owner.name(desc)} 的调用改成
     * {@code invokestatic 本类.bridgeName(bridgeDesc)}。返回改了几条。
     */
    public int redirectInvoke(String methodName, String methodDesc,
                              String owner, String name, String desc,
                              String bridgeName, String bridgeDesc) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int codeStart = code[0] + 8;
        int count = 0;
        for (int[] ins : instructions(methodName, methodDesc)) {
            int op = ins[1];
            if (op != 0xB6 && op != 0xB7 && op != 0xB8 && op != 0xB9) {   // virtual / special / static / interface
                continue;
            }
            int cpIndex = u2(body, codeStart + ins[0] + 1);
            String[] ref = methodRef(cpIndex);
            if (ref == null || !owner.equals(ref[0]) || !name.equals(ref[1]) || !desc.equals(ref[2])) {
                continue;
            }
            // 目标可能是 interface：invokestatic 到 interface 方法必须用
            // InterfaceMethodref，否则 JVM 报 "must be InterfaceMethodref constant"。
            int newIndex = addMethodRefFor(classNameInternal(),
                    bridgeName, bridgeDesc);
            body[codeStart + ins[0]] = (byte) INVOKESTATIC;
            writeU2(body, codeStart + ins[0] + 1, newIndex);
            if (op == 0xB9) {
                // invokeinterface 是 5 字节（opcode + index + count + 0），
                // invokestatic 只有 3 字节；不把后两个填充字节改成 nop，
                // 它们会被当成 iconst_0 / nop 之类的真实指令，栈立刻失衡。
                body[codeStart + ins[0] + 3] = 0;
                body[codeStart + ins[0] + 4] = 0;
            }
            count++;
        }
        return count;
    }

    /** 把目标方法里的 checkcast target 替换成 3 个 nop，栈不变。 */
    public int clearCheckcast(String methodName, String methodDesc, String targetInternal) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int codeStart = code[0] + 8;
        int count = 0;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xC0) {                    // checkcast
                continue;
            }
            int cpIndex = u2(body, codeStart + ins[0] + 1);
            String cls = classInternal(cpIndex);
            if (targetInternal.equals(cls)) {
                body[codeStart + ins[0]] = 0;
                body[codeStart + ins[0] + 1] = 0;
                body[codeStart + ins[0] + 2] = 0;
                count++;
            }
        }
        return count;
    }

    /**
     * 把方法 StackMapTable 里所有 Object_variable_info 的类从 from 改成 to。
     * 配合 clearCheckcast：checkcast 被抹掉后，局部变量槽的真实类型变成了
     * 父类，但 StackMapTable 仍写着子类，JVM 会 VerifyError；这里同步改掉。
     */
    public int retargetStackMapClass(String methodName, String methodDesc,
                                     String fromInternal, String toInternal) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int fromCp = addClass(fromInternal);
        int toCp = addClass(toInternal);
        int codeStart = code[0] + 8;
        int codeLen = u4(body, code[0] + 4);
        int exCountPos = codeStart + codeLen;
        int exCount = u2(body, exCountPos);
        int attrCountPos = exCountPos + 2 + exCount * 8;
        int attrCount = u2(body, attrCountPos);
        int p = attrCountPos + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, p);
            int len = u4(body, p + 2);
            int infoStart = p + 6;
            if (!"StackMapTable".equals(utf8(nameIdx))) {
                p = infoStart + len;
                continue;
            }
            int frames = u2(body, infoStart);
            int q = infoStart + 2;
            int changed = 0;
            for (int f = 0; f < frames; f++) {
                int frameType = body[q++] & 0xFF;
                if (frameType <= 63) {                       // same_frame
                    continue;
                }
                if (frameType <= 127) {                      // same_locals_1_stack_item
                    q = retargetVti(q, fromCp, toCp);
                    continue;
                }
                if (frameType == 247) {                      // same_locals_1_stack_item_extended
                    q += 2;
                    q = retargetVti(q, fromCp, toCp);
                } else if (frameType >= 248 && frameType <= 251) {
                    q += 2;                                  // chop / same_frame_extended
                } else if (frameType >= 252 && frameType <= 254) {
                    q += 2;                                  // offset_delta
                    int locals = frameType - 251;
                    for (int k = 0; k < locals; k++) {
                        q = retargetVti(q, fromCp, toCp);
                    }
                } else if (frameType == 255) {               // full_frame
                    q += 2;
                    int locals = u2(body, q);
                    q += 2;
                    for (int k = 0; k < locals; k++) {
                        q = retargetVti(q, fromCp, toCp);
                    }
                    int stack = u2(body, q);
                    q += 2;
                    for (int k = 0; k < stack; k++) {
                        q = retargetVti(q, fromCp, toCp);
                    }
                } else {
                    return 0;                                // reserved，放弃
                }
            }
            // 第二遍：真正改写（retargetVti 只算长度，下面按同逻辑再走一遍）
            q = infoStart + 2;
            for (int f = 0; f < frames; f++) {
                int frameType = body[q++] & 0xFF;
                if (frameType <= 63) {
                    continue;
                }
                if (frameType <= 127) {
                    changed += rewriteVti(q, fromCp, toCp);
                    q = retargetVti(q, fromCp, toCp);
                    continue;
                }
                if (frameType == 247) {
                    q += 2;
                    changed += rewriteVti(q, fromCp, toCp);
                    q = retargetVti(q, fromCp, toCp);
                } else if (frameType >= 248 && frameType <= 251) {
                    q += 2;
                } else if (frameType >= 252 && frameType <= 254) {
                    q += 2;
                    int locals = frameType - 251;
                    for (int k = 0; k < locals; k++) {
                        changed += rewriteVti(q, fromCp, toCp);
                        q = retargetVti(q, fromCp, toCp);
                    }
                } else if (frameType == 255) {
                    q += 2;
                    int locals = u2(body, q);
                    q += 2;
                    for (int k = 0; k < locals; k++) {
                        changed += rewriteVti(q, fromCp, toCp);
                        q = retargetVti(q, fromCp, toCp);
                    }
                    int stack = u2(body, q);
                    q += 2;
                    for (int k = 0; k < stack; k++) {
                        changed += rewriteVti(q, fromCp, toCp);
                        q = retargetVti(q, fromCp, toCp);
                    }
                }
            }
            return changed;
        }
        return 0;
    }

    /** 读完一个 verification_type_info，返回下一项偏移。 */
    private int retargetVti(int p, int fromCp, int toCp) {
        int tag = body[p] & 0xFF;
        if (tag <= 6) {
            return p + 1;
        }
        if (tag == 7) {
            return p + 3;
        }
        if (tag == 8) {
            return p + 3;
        }
        return p + 1;
    }

    /** 若该 verification_type_info 是 Object 且指向 fromCp，则改成 toCp。 */
    private int rewriteVti(int p, int fromCp, int toCp) {
        int tag = body[p] & 0xFF;
        if (tag != 7) {
            return 0;
        }
        int cp = u2(body, p + 1);
        if (cp != fromCp) {
            return 0;
        }
        body[p + 1] = (byte) (toCp >> 8);
        body[p + 2] = (byte) toCp;
        return 1;
    }

    /** 目标方法里所有访问 owner.name:desc 的 getfield/putfield 偏移（@Inject(FIELD) 用）。 */
    public List<Integer> fieldOffsets(String methodName, String methodDesc,
                                      String owner, String name, String fieldDesc) {
        List<Integer> out = new ArrayList<>();
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return out;
        }
        int codeStart = code[0] + 8;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xB4 && ins[1] != 0xB5) {    // getfield / putfield
                continue;
            }
            String[] ref = fieldRef(u2(body, codeStart + ins[0] + 1));
            if (ref != null && owner.equals(ref[0]) && name.equals(ref[1])
                    && fieldDesc.equals(ref[2])) {
                out.add(ins[0]);
            }
        }
        return out;
    }

    /** 把目标方法里的 getfield owner.name:desc 换成 invokestatic 桥。返回改了几条。 */
    public int redirectFieldGet(String methodName, String methodDesc,
                                String owner, String name, String fieldDesc,
                                String bridgeName, String bridgeDesc) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int codeStart = code[0] + 8;
        int count = 0;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xB4) {                     // getfield
                continue;
            }
            int cpIndex = u2(body, codeStart + ins[0] + 1);
            String[] ref = fieldRef(cpIndex);
            if (ref == null || !owner.equals(ref[0]) || !name.equals(ref[1])
                    || !fieldDesc.equals(ref[2])) {
                continue;
            }
            // 目标可能是 interface：invokestatic 到 interface 方法必须用
            // InterfaceMethodref，否则 JVM 报 "must be InterfaceMethodref constant"。
            int newIndex = addMethodRefFor(classNameInternal(),
                    bridgeName, bridgeDesc);
            body[codeStart + ins[0]] = (byte) INVOKESTATIC;
            writeU2(body, codeStart + ins[0] + 1, newIndex);
            count++;
        }
        return count;
    }

    /** 把目标方法里的 getstatic owner.name:desc 换成 invokestatic 桥。返回改了几条。 */
    public int redirectStaticFieldGet(String methodName, String methodDesc,
                                      String owner, String name, String fieldDesc,
                                      String bridgeOwner, String bridgeName, String bridgeDesc) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int codeStart = code[0] + 8;
        int count = 0;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xB2) {                     // getstatic
                continue;
            }
            int cpIndex = u2(body, codeStart + ins[0] + 1);
            String[] ref = fieldRef(cpIndex);
            if (ref == null || !owner.equals(ref[0]) || !name.equals(ref[1])
                    || !fieldDesc.equals(ref[2])) {
                continue;
            }
            int newIndex = addMethodRefFor(bridgeOwner, bridgeName, bridgeDesc);
            body[codeStart + ins[0]] = (byte) INVOKESTATIC;
            writeU2(body, codeStart + ins[0] + 1, newIndex);
            count++;
        }
        return count;
    }

    /** 把目标方法里的 putfield owner.name:desc 换成 invokestatic 桥。返回改了几条。 */
    public int redirectFieldPut(String methodName, String methodDesc,
                                String owner, String name, String fieldDesc,
                                String bridgeName, String bridgeDesc) {
        int[] code = locateCode(methodName, methodDesc);
        if (code == null) {
            return 0;
        }
        int codeStart = code[0] + 8;
        int count = 0;
        for (int[] ins : instructions(methodName, methodDesc)) {
            if (ins[1] != 0xB5) {                     // putfield
                continue;
            }
            int cpIndex = u2(body, codeStart + ins[0] + 1);
            String[] ref = fieldRef(cpIndex);
            if (ref == null || !owner.equals(ref[0]) || !name.equals(ref[1])
                    || !fieldDesc.equals(ref[2])) {
                continue;
            }
            // 目标可能是 interface：invokestatic 到 interface 方法必须用
            // InterfaceMethodref，否则 JVM 报 "must be InterfaceMethodref constant"。
            int newIndex = addMethodRefFor(classNameInternal(),
                    bridgeName, bridgeDesc);
            body[codeStart + ins[0]] = (byte) INVOKESTATIC;
            writeU2(body, codeStart + ins[0] + 1, newIndex);
            count++;
        }
        return count;
    }

    /** 常量池 #idx 若是字段引用，返回 {owner, name, descriptor}。 */
    private String[] fieldRef(int idx) {
        if (idx <= 0 || idx >= cpCount) {
            return null;
        }
        Entry e = entries[idx];
        if (e == null || e.tag != 9) {
            return null;
        }
        int classIdx = u2(e.raw, 0);
        int natIdx = u2(e.raw, 2);
        Entry c = entries[classIdx];
        Entry n = entries[natIdx];
        if (c == null || c.tag != 7 || n == null || n.tag != 12) {
            return null;
        }
        return new String[]{utf8(u2(c.raw, 0)), utf8(u2(n.raw, 0)), utf8(u2(n.raw, 2))};
    }

    /** 本类的内部名。 */
    private String classNameInternal() {
        int idx = u2(body, 2);                        // this_class
        Entry e = entries[idx];
        return e == null || e.tag != 7 ? null : utf8(u2(e.raw, 0));
    }

    /** 常量池 #idx 若是方法引用，返回 {owner, name, descriptor}。 */
    private String[] methodRef(int idx) {
        if (idx <= 0 || idx >= cpCount) {
            return null;
        }
        Entry e = entries[idx];
        if (e == null || (e.tag != 10 && e.tag != 11)) {   // Methodref / InterfaceMethodref
            return null;
        }
        int classIdx = u2(e.raw, 0);
        int natIdx = u2(e.raw, 2);
        Entry c = entries[classIdx];
        Entry n = entries[natIdx];
        if (c == null || c.tag != 7 || n == null || n.tag != 12) {
            return null;
        }
        return new String[]{utf8(u2(c.raw, 0)), utf8(u2(n.raw, 0)), utf8(u2(n.raw, 2))};
    }

    private int nextBridgeIndex() {
        int max = 0;
        for (String[] m : methods()) {
            if (!m[0].startsWith("mcbridge$")) {
                continue;
            }
            int last = m[0].lastIndexOf('$');
            try {
                max = Math.max(max, Integer.parseInt(m[0].substring(last + 1)));
            } catch (NumberFormatException ignored) {
            }
        }
        return max + 1;
    }

    /**
     * @Shadow 方法改写：把 mixin 里声明（通常是 abstract）的方法换成
     * "把 this + 参数交给 Hook.shadowInvoke，再由它反射调用当前目标实例" 的转发体。
     *
     * 为什么必须改写：mixin 并没有被合并进目标类，实例是另一个对象；
     * 原样保留 abstract 方法会在第一次调用时 AbstractMethodError。
     *
     * @return 改写了返回 true；方法不存在或是 static 返回 false
     */
    public boolean rewriteShadowMethod(String methodName, String methodDescriptor) throws IOException {
        return rewriteShadowMethod(methodName, methodDescriptor, null);
    }

    /**
     * @Shadow 方法改写（实例 + static 两种）。
     *
     * <p>实例方法把 {@code this} 交给 Hook，由 ThreadLocal 里的当前目标实例调用；
     * static 方法没有 this，改成把 {@code targetClass} 的名字交给 Hook，由 Hook
     * 从当前目标实例的类（或指定类）反射调用静态方法。</p>
     *
     * @param targetClass static 方法要转发的目标类内部名；实例方法可以为 null
     * @return 改写了返回 true；方法不存在，或 static 但没给 targetClass，返回 false
     */
    public boolean rewriteShadowMethod(String methodName, String methodDescriptor,
                                       String targetClass) throws IOException {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        int flags = mi[2];
        boolean isStatic = (flags & 0x0008) != 0;
        if (isStatic && targetClass == null) {         // static：没有目标类名可转发
            return false;
        }
        String args = methodDescriptor.substring(1, methodDescriptor.indexOf(')'));
        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        List<String> argTypes = descriptorTypes(args);
        int argSlots = localSlots(args);

        ByteArrayOutputStream codeOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(codeOut);

        int nameIdx = addString(methodName);
        int descIdx = addString(methodDescriptor);
        int hookRef;
        if (isStatic) {
            hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                    addNameAndType("shadowInvokeStatic",
                            "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
        } else {
            hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                    addNameAndType("shadowInvoke",
                            "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));
        }

        if (isStatic) {
            c.writeByte(LDC_W);                      // 目标类内部名
            c.writeShort(addString(targetClass));
        } else {
            c.writeByte(ALOAD_0);                    // mixin 实例（只用来定位 handler）
        }
        c.writeByte(LDC_W);
        c.writeShort(nameIdx);
        c.writeByte(LDC_W);
        c.writeShort(descIdx);
        pushInt(c, argTypes.size());
        c.writeByte(0xBD);                           // anewarray java/lang/Object
        c.writeShort(addClass("java/lang/Object"));

        int slot = isStatic ? 0 : 1;                 // 实例方法 0 是 this，static 从 0 开始
        for (int i = 0; i < argTypes.size(); i++) {
            String t = argTypes.get(i);
            c.writeByte(0x59);                       // dup：留下数组给下一次 aastore
            pushInt(c, i);
            switch (t.charAt(0)) {
                case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
            }
            c.writeByte(0x53);                       // aastore
        }
        c.writeByte(INVOKESTATIC);
        c.writeShort(hookRef);
        emitReturn(c, retDesc);
        byte[] stub = codeOut.toByteArray();

        // 新 method_info：沿用名字/描述符，去掉 abstract/native，挂一个简单 Code。
        int newFlags = flags & ~(0x0400 | 0x0100);
        int codeNameIdx = addUtf8("Code");
        ByteArrayOutputStream mOut = new ByteArrayOutputStream();
        DataOutputStream m = new DataOutputStream(mOut);
        m.writeShort(newFlags);
        m.writeShort(mi[3]);
        m.writeShort(mi[4]);
        m.writeShort(1);                             // attributes_count
        m.writeShort(codeNameIdx);
        m.writeInt(2 + 2 + 4 + stub.length + 2 + 2);
        m.writeShort(16);                            // max_stack
        m.writeShort((isStatic ? 0 : 1) + argSlots); // max_locals
        m.writeInt(stub.length);
        m.write(stub);
        m.writeShort(0);                             // exception_table_length
        m.writeShort(0);                             // attributes_count（无 StackMap，直线代码）

        replaceBodyRange(mi[0], mi[1], mOut.toByteArray());
        return true;
    }

    /**
     * @Accessor 静态 getter 改写：mixin 接口里原本是
     * {@code throw new AssertionError()} 的方法，改成从目标类读静态字段。
     *
     * <p>这里不把接口合并进目标类，所以私有字段只能用反射读；返回值必须是
     * 引用类型，基本类型暂不冒充支持。</p>
     */
    public boolean rewriteAccessor(String targetClass, String methodName,
                                   String methodDescriptor, String fieldName) throws IOException {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        String args = methodDescriptor.substring(1, methodDescriptor.indexOf(')'));
        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        if (!args.isEmpty() || !(retDesc.startsWith("L") || retDesc.startsWith("["))) {
            return false;
        }
        ByteArrayOutputStream codeOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(codeOut);
        boolean isStatic = (mi[2] & 0x0008) != 0;
        if (!isStatic) {
            c.writeByte(ALOAD_0);                    // 实例 accessor：先把 this 压栈
        }
        c.writeByte(LDC_W);
        c.writeShort(addString(targetClass));
        c.writeByte(LDC_W);
        c.writeShort(addString(fieldName));
        c.writeByte(INVOKESTATIC);
        c.writeShort(addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(isStatic ? "getStaticField" : "getInstanceField",
                        isStatic
                                ? "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;"
                                : "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)Ljava/lang/Object;")));
        c.writeByte(0xC0);                           // checkcast
        c.writeShort(retDesc.startsWith("L")
                ? addClass(retDesc.substring(1, retDesc.length() - 1))
                : addClass(retDesc));
        c.writeByte(0xB0);                           // areturn
        byte[] stub = codeOut.toByteArray();

        int flags = mi[2] & ~(0x0400 | 0x0100);      // 去掉 abstract / native
        int codeNameIdx = addUtf8("Code");
        ByteArrayOutputStream mOut = new ByteArrayOutputStream();
        DataOutputStream m = new DataOutputStream(mOut);
        m.writeShort(flags);
        m.writeShort(mi[3]);
        m.writeShort(mi[4]);
        m.writeShort(1);
        m.writeShort(codeNameIdx);
        m.writeInt(2 + 2 + 4 + stub.length + 2 + 2);
        m.writeShort(3);                             // max_stack
        m.writeShort(isStatic ? 0 : 1);              // max_locals（实例 accessor 有 this）
        m.writeInt(stub.length);
        m.write(stub);
        m.writeShort(0);                             // exception_table_length
        m.writeShort(0);                             // attributes_count
        replaceBodyRange(mi[0], mi[1], mOut.toByteArray());
        return true;
    }

    /**
     * 把整个方法体替换成 Hook 静态调用（用于没法用普通 @Inject 表达的
     * @WrapOperation：直接把被包裹方法的返回值交给同样的静态钩子）。
     */
    public boolean overrideMethodBodyWithStaticCall(String methodName, String methodDescriptor,
                                                     String hookOwner, String hookName, String hookDesc)
            throws IOException {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        boolean isStatic = (mi[2] & 0x0008) != 0;
        String args = methodDescriptor.substring(1, methodDescriptor.indexOf(')'));
        ByteArrayOutputStream codeOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(codeOut);
        int stack = 0;
        int locals = 0;
        if (!isStatic) {
            c.writeByte(ALOAD_0);
            stack = 1;
            locals = 1;
        }
        int p = 0;
        while (p < args.length()) {
            char ch = args.charAt(p);
            switch (ch) {
                case 'Z': case 'B': case 'C': case 'S': case 'I':
                    emitLocalLoad(c, 'I', locals);
                    stack++; locals++; p++; break;
                case 'J':
                    emitLocalLoad(c, 'J', locals);
                    stack += 2; locals += 2; p++; break;
                case 'F':
                    emitLocalLoad(c, 'F', locals);
                    stack++; locals++; p++; break;
                case 'D':
                    emitLocalLoad(c, 'D', locals);
                    stack += 2; locals += 2; p++; break;
                case 'L': {
                    int end = args.indexOf(';', p);
                    emitLocalLoad(c, 'L', locals);
                    stack++; locals++; p = end + 1; break;
                }
                case '[': {
                    int end = p + 1;
                    while (end < args.length() && args.charAt(end) == '[') {
                        end++;
                    }
                    if (args.charAt(end) == 'L') {
                        end = args.indexOf(';', end) + 1;
                    } else {
                        end++;
                    }
                    emitLocalLoad(c, 'L', locals);
                    stack++; locals++; p = end; break;
                }
                default:
                    throw new IOException("bad method descriptor: " + methodDescriptor);
            }
            if (locals > 255) {
                throw new IOException("too many locals: " + methodDescriptor);
            }
        }
        c.writeByte(INVOKESTATIC);
        c.writeShort(addMethodRef(addClass(hookOwner), addNameAndType(hookName, hookDesc)));
        String ret = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        if ("V".equals(ret)) {
            c.writeByte(RETURN);
        } else if ("Z".equals(ret) || "B".equals(ret) || "C".equals(ret)
                || "S".equals(ret) || "I".equals(ret)) {
            c.writeByte(IRETURN);
        } else if ("J".equals(ret)) {
            c.writeByte(LRETURN);
        } else if ("F".equals(ret)) {
            c.writeByte(FRETURN);
        } else if ("D".equals(ret)) {
            c.writeByte(DRETURN);
        } else {
            if (ret.startsWith("L") || ret.startsWith("[")) {
                c.writeByte(0xC0);                       // checkcast
                c.writeShort(ret.startsWith("L")
                        ? addClass(ret.substring(1, ret.length() - 1))
                        : addClass(ret));
            }
            c.writeByte(ARETURN);
        }
        int maxStack = Math.max(stack, 1);
        byte[] code = codeOut.toByteArray();

        ByteArrayOutputStream mOut = new ByteArrayOutputStream();
        DataOutputStream m = new DataOutputStream(mOut);
        m.writeShort(mi[2]);
        m.writeShort(mi[3]);
        m.writeShort(mi[4]);
        m.writeShort(1);
        m.writeShort(addUtf8("Code"));
        m.writeInt(2 + 2 + 4 + code.length + 2 + 2);
        m.writeShort(maxStack);
        m.writeShort(locals);
        m.writeInt(code.length);
        m.write(code);
        m.writeShort(0);
        m.writeShort(0);
        replaceBodyRange(mi[0], mi[1], mOut.toByteArray());
        return true;
    }

    private static void emitLocalLoad(DataOutputStream c, char type, int index) throws IOException {
        int normal;
        int shortBase;
        switch (type) {
            case 'L': normal = 0x19; shortBase = 0x2A; break;
            case 'J': normal = 0x16; shortBase = 0x1E; break;
            case 'F': normal = 0x17; shortBase = 0x22; break;
            case 'D': normal = 0x18; shortBase = 0x26; break;
            default:  normal = 0x15; shortBase = 0x1A; break;
        }
        if (index <= 3) {
            c.writeByte(shortBase + index);
        } else {
            c.writeByte(normal);
            c.writeByte(index);
        }
    }

    /** Access Widener 的极简替代：把指定方法/构造器改成 public。 */
    public boolean makeMethodPublic(String methodName, String methodDescriptor) {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        int flags = mi[2] & ~(0x0002 | 0x0004);       // 去掉 private / protected
        writeU2(body, mi[0], flags | 0x0001);         // 加 public
        return true;
    }

    /**
     * 把类里所有方法改成 public。
     * Blocks 的 always(...) 在 26.3 是 private，TFBlocks 直接调用；
     * 只对 Blocks 这种静态工具类使用，避免影响普通宿主类。
     */
    public int makeAllMethodsPublic() {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }
        int methodCount = u2(body, p);
        p += 2;
        int n = 0;
        for (int i = 0; i < methodCount; i++) {
            int flags = u2(body, p);
            int next = (flags & ~(0x0002 | 0x0004)) | 0x0001;
            if (next != flags) {
                writeU2(body, p, next);
                n++;
            }
            p = skipMember(p);
        }
        return n;
    }

    public int makeAllFieldsPublic() {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        int n = 0;
        for (int i = 0; i < fieldCount; i++) {
            int flags = u2(body, p);
            int next = (flags & ~(0x0002 | 0x0004)) | 0x0001;
            if (next != flags) {
                writeU2(body, p, next);
                n++;
            }
            p = skipMember(p);
        }
        return n;
    }

    /** 让所有实例/静态字段可从任意类写入（去 private/protected/final）。 */
    public int makeAllFieldsWritable() {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        int n = 0;
        for (int i = 0; i < fieldCount; i++) {
            int flags = u2(body, p);
            int next = (flags & ~(0x0002 | 0x0004 | 0x0010)) | 0x0001;
            if (next != flags) {
                writeU2(body, p, next);
                n++;
            }
            p = skipMember(p);
        }
        return n;
    }

    /**
     * 把类里所有构造器改成 public。
     * 26.3 的 IronBarsBlock、CrossCollisionBlock 等方块构造器是 protected，
     * 大型 Mod 在别的包里直接 new 它们，靠逐条 AW 补不完；统一放开只改可见性。
     */
    public int makeConstructorsPublic() {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }
        int methodCount = u2(body, p);
        p += 2;
        int n = 0;
        for (int i = 0; i < methodCount; i++) {
            int flags = u2(body, p);
            if ("<init>".equals(utf8(u2(body, p + 2)))) {
                int next = (flags & ~(0x0002 | 0x0004)) | 0x0001;
                if (next != flags) {
                    writeU2(body, p, next);
                    n++;
                }
            }
            p = skipMember(p);
        }
        return n;
    }

    /** 把类本身改成 public（AW: accessible class）。 */
    public boolean makeClassPublic() {        int flags = u2(body, 0);
        if ((flags & 0x0001) != 0 && (flags & (0x0002 | 0x0004)) == 0) {
            return false;
        }
        writeU2(body, 0, (flags & ~(0x0002 | 0x0004)) | 0x0001);
        return true;
    }

    /** 去掉类级 final（AW: extendable class）。 */
    public boolean clearClassFinal() {
        int flags = u2(body, 0);
        if ((flags & 0x0010) == 0) {
            return false;
        }
        writeU2(body, 0, flags & ~0x0010);
        return true;
    }

    /** 去掉方法 final（AW: extendable method）。 */
    public boolean clearMethodFinal(String methodName, String methodDescriptor) {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        int flags = mi[2];
        if ((flags & 0x0010) == 0) {
            return false;
        }
        writeU2(body, mi[0], flags & ~0x0010);
        return true;
    }

    /** 定位 field_info：[start,end,accessFlags,nameIdx,descIdx]。 */
    private int[] findFieldInfo(String name, String descriptor) {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            int start = p;
            int flags = u2(body, p);
            int nameIdx = u2(body, p + 2);
            int descIdx = u2(body, p + 4);
            int end = skipMember(p);
            if (name.equals(utf8(nameIdx))
                    && (descriptor == null || descriptor.isEmpty()
                    || descriptor.equals(utf8(descIdx)))) {
                return new int[]{start, end, flags, nameIdx, descIdx};
            }
            p = end;
        }
        return null;
    }

    /** 把字段改成 public（AW: accessible field）。 */
    public boolean makeFieldPublic(String fieldName, String fieldDesc) {
        int[] fi = findFieldInfo(fieldName, fieldDesc);
        if (fi == null) {
            return false;
        }
        int flags = fi[2] & ~(0x0002 | 0x0004);
        writeU2(body, fi[0], flags | 0x0001);
        return true;
    }

    /** 去掉字段 final（AW: mutable field）。 */
    public boolean clearFieldFinal(String fieldName, String fieldDesc) {
        int[] fi = findFieldInfo(fieldName, fieldDesc);
        if (fi == null) {
            return false;
        }
        int flags = fi[2];
        if ((flags & 0x0010) == 0) {
            return false;
        }
        writeU2(body, fi[0], flags & ~0x0010);
        return true;
    }

    /**
     * 应用一个类的 Access Widener 规则。
     * 每条规则是 {kind, targetType, name, desc}；
     * kind=accessible/extendable/mutable，targetType=class/method/field。
     * 返回实际改动的条数。
     */
    public int applyAccessWidener(java.util.List<String[]> rules) {
        int n = 0;
        for (String[] r : rules) {
            if (r == null || r.length < 4) {
                continue;
            }
            String kind = r[0];
            String type = r[1];
            String name = r[2];
            String desc = r[3];
            boolean changed = false;
            if (type.equals("class")) {
                if (kind.equals("accessible")) {
                    changed = makeClassPublic();
                } else if (kind.equals("extendable")) {
                    changed = clearClassFinal();
                }
            } else if (type.equals("method")) {
                if (kind.equals("accessible")) {
                    changed = makeMethodPublic(name, desc);
                } else if (kind.equals("extendable")) {
                    changed = clearMethodFinal(name, desc);
                }
            } else if (type.equals("field")) {
                if (kind.equals("accessible")) {
                    changed = makeFieldPublic(name, desc);
                } else if (kind.equals("mutable")) {
                    changed = clearFieldFinal(name, desc);
                }
            }
            if (changed) {
                n++;
            }
        }
        return n;
    }

    /** 把接口方法参数装成 Object[]，返回下一个可用局部变量槽。 */
    private int emitArgsArray(DataOutputStream c, java.util.List<String> argTypes,
                              int startSlot) throws IOException {
        pushInt(c, argTypes.size());
        c.writeByte(0xBD);                           // anewarray
        c.writeShort(addClass("java/lang/Object"));
        int slot = startSlot;
        for (int i = 0; i < argTypes.size(); i++) {
            String t = argTypes.get(i);
            c.writeByte(0x59);                       // dup
            pushInt(c, i);
            switch (t.charAt(0)) {
                case 'J' -> { emitLocalLoad(c, 'J', slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                case 'D' -> { emitLocalLoad(c, 'D', slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                case 'F' -> { emitLocalLoad(c, 'F', slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                case 'L', '[' -> { emitLocalLoad(c, 'L', slot); slot += 1; }
                case 'Z' -> { emitLocalLoad(c, 'I', slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                case 'B' -> { emitLocalLoad(c, 'I', slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                case 'C' -> { emitLocalLoad(c, 'I', slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                case 'S' -> { emitLocalLoad(c, 'I', slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                default -> { emitLocalLoad(c, 'I', slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
            }
            c.writeByte(0x53);                       // aastore
        }
        return slot;
    }

    /** @Invoker：把 mixin 接口里的无参方法改成调用目标类实例方法的默认方法。 */
    public boolean rewriteInvoker(String targetClass, String methodName, String methodDescriptor,
                                  String targetMethod) throws IOException {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return false;
        }
        String args = methodDescriptor.substring(1, methodDescriptor.indexOf(')'));
        java.util.List<String> argTypes = descriptorTypes(args);
        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        boolean isStatic = (mi[2] & 0x0008) != 0;
        int slot = isStatic ? 0 : 1;
        ByteArrayOutputStream codeOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(codeOut);
        if (isStatic) {
            c.writeByte(LDC_W);
            c.writeShort(addString(targetClass));
        } else {
            c.writeByte(ALOAD_0);
        }
        c.writeByte(LDC_W);
        c.writeShort(addString(targetMethod));
        c.writeByte(LDC_W);
        c.writeShort(addString(methodDescriptor));
        slot = emitArgsArray(c, argTypes, slot);
        c.writeByte(INVOKESTATIC);
        c.writeShort(addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(isStatic ? "invokeTargetStatic" : "invokeTarget",
                        isStatic
                                ? "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"
                                : "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;")));
        switch (retDesc) {
            case "I":
                c.writeByte(0xC0); c.writeShort(addClass("java/lang/Integer"));
                c.writeByte(INVOKEVIRTUAL); c.writeShort(addMethodRef(addClass("java/lang/Integer"),
                        addNameAndType("intValue", "()I")));
                c.writeByte(0xAC); break;             // ireturn
            case "Z":
                c.writeByte(0xC0); c.writeShort(addClass("java/lang/Boolean"));
                c.writeByte(INVOKEVIRTUAL); c.writeShort(addMethodRef(addClass("java/lang/Boolean"),
                        addNameAndType("booleanValue", "()Z")));
                c.writeByte(0xAC); break;
            case "J":
                c.writeByte(0xC0); c.writeShort(addClass("java/lang/Long"));
                c.writeByte(INVOKEVIRTUAL); c.writeShort(addMethodRef(addClass("java/lang/Long"),
                        addNameAndType("longValue", "()J")));
                c.writeByte(0xAD); break;             // lreturn
            case "F":
                c.writeByte(0xC0); c.writeShort(addClass("java/lang/Float"));
                c.writeByte(INVOKEVIRTUAL); c.writeShort(addMethodRef(addClass("java/lang/Float"),
                        addNameAndType("floatValue", "()F")));
                c.writeByte(0xAE); break;             // freturn
            case "D":
                c.writeByte(0xC0); c.writeShort(addClass("java/lang/Double"));
                c.writeByte(INVOKEVIRTUAL); c.writeShort(addMethodRef(addClass("java/lang/Double"),
                        addNameAndType("doubleValue", "()D")));
                c.writeByte(0xAF); break;             // dreturn
            case "V":
                c.writeByte(0x57);                    // pop
                c.writeByte(RETURN);
                break;
            default:
                c.writeByte(0xC0);
                c.writeShort(retDesc.startsWith("L")
                        ? addClass(retDesc.substring(1, retDesc.length() - 1))
                        : addClass(retDesc));
                c.writeByte(ARETURN);
                break;
        }
        byte[] code = codeOut.toByteArray();
        ByteArrayOutputStream mOut = new ByteArrayOutputStream();
        DataOutputStream m = new DataOutputStream(mOut);
        int flags = mi[2] & ~(0x0400 | 0x0100);       // 去掉 abstract/native，保留 interface default
        m.writeShort(flags);
        m.writeShort(mi[3]);
        m.writeShort(mi[4]);
        m.writeShort(1);
        m.writeShort(addUtf8("Code"));
        m.writeInt(2 + 2 + 4 + code.length + 2 + 2);
        m.writeShort(Math.max(5, 8 + argTypes.size() * 2));
        m.writeShort(Math.max(1, slot));
        m.writeInt(code.length);
        m.write(code);
        m.writeShort(0);
        m.writeShort(0);
        replaceBodyRange(mi[0], mi[1], mOut.toByteArray());
        return true;
    }

    /** 把 class 的 ACC_PUBLIC 打开；包级私有内部类被 mixin 访问时会报 IllegalAccessError。 */
    /** 把 class 的 ACC_PUBLIC 打开；包级私有内部类被 mixin 访问时会报 IllegalAccessError。 */
    public static byte[] makeClassPublic(byte[] bytes) {
        try {
            ClassFile cf = parse(bytes);
            int flags = u2(cf.body, 0);
            if ((flags & 0x0001) != 0) {
                return bytes;
            }
            byte[] body = cf.body.clone();
            body[0] = (byte) (((flags | 0x0001) >> 8) & 0xFF);
            body[1] = (byte) ((flags | 0x0001) & 0xFF);
            cf.body = body;
            return cf.toBytes();
        } catch (Throwable t) {
            return bytes;
        }
    }

    public boolean isInterface() {
        return (u2(body, 0) & 0x0200) != 0;
    }

    /** abstract mixin 类在方法被补全后必须去掉类级 ACC_ABSTRACT，否则 newInstance 失败。 */
    public boolean clearClassAbstract() {
        int flags = u2(body, 0);
        if ((flags & 0x0200) != 0) {
            return false;                            // interface 必须保留 ACC_ABSTRACT
        }
        if ((flags & 0x0400) == 0) {
            return false;
        }
        writeU2(body, 0, flags & ~0x0400);
        return true;
    }

    /**
     * 把指定方法改成 abstract 并移除 Code 属性。
     * 用于多个 mixin 接口在同一目标类上声明同名 default 方法时：
     * 保留接口本身（让 mixin 里的强转合法），把后来的 default 降为 abstract，
     * 由先挂上的那个 default 提供实现，JVM 不再报 Conflicting default methods。
     */
    public byte[] makeMethodAbstract(String name, String descriptor) throws IOException {
        int[] m = findMethodInfo(name, descriptor);
        if (m == null) {
            return null;
        }
        int start = m[0];
        int end = m[1];
        int flags = m[2];
        int p = start + 6;
        int attrCount = u2(body, p);
        p += 2;
        ByteArrayOutputStream kept = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(kept);
        int keepCount = 0;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, p);
            int len = u4(body, p + 2);
            int infoStart = p + 6;
            if (!"Code".equals(utf8(nameIdx))) {
                out.writeShort(nameIdx);
                out.writeInt(len);
                out.write(body, infoStart, len);
                keepCount++;
            }
            p = infoStart + len;
        }
        if (keepCount == attrCount) {
            return null;
        }
        ByteArrayOutputStream mi = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(mi);
        int newFlags = (flags | 0x0400) & ~(0x0008 | 0x0010 | 0x0020 | 0x0100 | 0x0200);
        d.writeShort(newFlags);
        d.writeShort(m[3]);
        d.writeShort(m[4]);
        d.writeShort(keepCount);
        d.write(kept.toByteArray());
        replaceBodyRange(start, end, mi.toByteArray());
        return toBytes();
    }

    /**
     * 把无参静态方法替换成：invokestatic hook()Ljava/lang/Object;
     * checkcast <castInternal>; areturn。给 Fabric API 的静态 @Accessor 兜底。
     */
    public byte[] setObjectHookReturn(String name, String descriptor,
                                      String ownerInternal, String hookName, String hookDesc,
                                      String castInternal) throws IOException {
        int[] m = findMethodInfo(name, descriptor);
        if (m == null) {
            return null;
        }
        int start = m[0];
        int end = m[1];
        int flags = (m[2] | 0x0008 | 0x0001) & ~(0x0400 | 0x0010 | 0x0020 | 0x0100 | 0x0200);
        int methodIdx = addMethodRefFor(ownerInternal, hookName, hookDesc);
        int castIdx = addClass(castInternal);
        int codeNameIdx = addUtf8("Code");
        byte[] info = new byte[19];
        int q = 0;
        writeU2(info, q, 1);              // max_stack
        q += 2;
        writeU2(info, q, 0);              // max_locals
        q += 2;
        putS4(info, q, 7);                // code_length
        q += 4;
        info[q++] = (byte) INVOKESTATIC;
        writeU2(info, q, methodIdx);
        q += 2;
        info[q++] = (byte) 0xC0;          // checkcast
        writeU2(info, q, castIdx);
        q += 2;
        info[q++] = (byte) ARETURN;
        writeU2(info, q, 0);              // exception_table_length
        q += 2;
        writeU2(info, q, 0);              // attributes_count
        ByteArrayOutputStream mi = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(mi);
        d.writeShort(flags);
        d.writeShort(m[3]);
        d.writeShort(m[4]);
        d.writeShort(1);
        d.writeShort(codeNameIdx);
        d.writeInt(info.length);
        d.write(info);
        replaceBodyRange(start, end, mi.toByteArray());
        return toBytes();
    }

    /**
     * 把无参 int 方法整体替换成 `return value`。
     * 给 Fabric API 的 @Accessor 静态方法兜底：目标字段是 private static final
     * 常量（ClientboundCustomPayloadPacket.MAX_PAYLOAD_SIZE），加载器没合并
     * accessor 时可以直接返回同一个常量。
     */
    public byte[] setIntReturn(String name, String descriptor, int value) throws IOException {
        int[] m = findMethodInfo(name, descriptor);
        if (m == null) {
            return null;
        }
        int start = m[0];
        int end = m[1];
        int flags = (m[2] | 0x0008 | 0x0001) & ~(0x0400 | 0x0010 | 0x0020 | 0x0100 | 0x0200);
        int intIdx = addInteger(value);
        int codeNameIdx = addUtf8("Code");
        byte[] info = new byte[16];
        int q = 0;
        writeU2(info, q, 1);              // max_stack
        q += 2;
        writeU2(info, q, 0);              // max_locals
        q += 2;
        putS4(info, q, 4);              // code_length: ldc_w + ireturn
        q += 4;
        info[q++] = (byte) 0x13;          // ldc_w
        writeU2(info, q, intIdx);
        q += 2;
        info[q++] = (byte) IRETURN;
        writeU2(info, q, 0);              // exception_table_length
        q += 2;
        writeU2(info, q, 0);              // attributes_count
        q += 2;
        ByteArrayOutputStream mi = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(mi);
        d.writeShort(flags);
        d.writeShort(m[3]);
        d.writeShort(m[4]);
        d.writeShort(1);
        d.writeShort(codeNameIdx);
        d.writeInt(info.length);
        d.write(info);
        replaceBodyRange(start, end, mi.toByteArray());
        return toBytes();
    }
    private int[] findMethodInfo(String name, String descriptor) {
        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }
        int methodCount = u2(body, p);
        p += 2;
        for (int i = 0; i < methodCount; i++) {
            int start = p;
            int flags = u2(body, p);
            int nameIdx = u2(body, p + 2);
            int descIdx = u2(body, p + 4);
            int end = skipMember(p);
            if (name.equals(utf8(nameIdx)) && descriptor.equals(utf8(descIdx))) {
                return new int[]{start, end, flags, nameIdx, descIdx};
            }
            p = end;
        }
        return null;
    }

    private void replaceBodyRange(int start, int end, byte[] replacement) {
        byte[] grown = new byte[body.length - (end - start) + replacement.length];
        System.arraycopy(body, 0, grown, 0, start);
        System.arraycopy(replacement, 0, grown, start, replacement.length);
        System.arraycopy(body, end, grown, start + replacement.length, body.length - end);
        body = grown;
    }

    /**
     * 可取消的 HEAD 注入：前缀比普通 HEAD 长，所以不能复用固定 8 字节的 injectHead。
     *
     * 前缀（withThis=false）：
     *   ldc_w marker
     *   new CallbackInfo / dup / invokespecial <init>
     *   invokestatic Hook.recordInfo(String, CallbackInfo)Z
     *   ifeq L
     *   <default return>
     *   nop...              ; 补到 4 的倍数，保住 switch padding
     * L:
     *
     * 前缀长度是 4 的倍数，因此原方法里的所有分支相对位移不变；
     * 只需要给异常表、行号、局部变量和 StackMap 第一帧整体加 prefixLen。
     */
    public byte[] injectHeadCancel(String methodName, String methodDescriptor,
                                   String marker, boolean withThis) throws IOException {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        byte[] defaultReturn = defaultReturn(retDesc);
        int baseLen = 3 + (withThis ? 1 : 0) + 3 + 3 + defaultReturn.length;
        int prefixLen = ((baseLen + 3) / 4) * 4;
        byte[] prefix = new byte[prefixLen];
        int q = 0;
        if (withThis) {
            prefix[q++] = (byte) ALOAD_0;
        }
        prefix[q++] = (byte) LDC_W;
        writeU2(prefix, q, addString(marker));
        q += 2;
        prefix[q++] = (byte) INVOKESTATIC;            // Hook.newCallbackInfoAndRecord...
        writeU2(prefix, q, addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(withThis ? "newCallbackInfoAndRecordWithThis" : "newCallbackInfoAndRecord",
                        withThis ? "(Ljava/lang/String;Ljava/lang/Object;)Z"
                                : "(Ljava/lang/String;)Z")));
        q += 2;
        // padding 必须放在 ifeq 之前：放在 return 之后会留下"return 后面还有一条
        // 死指令"的形态，JVM 的校验器仍会要求那个位置有栈帧。
        while (q < prefixLen - 3 - defaultReturn.length) {
            prefix[q++] = (byte) NOP;
        }
        int branchPos = q;
        prefix[q++] = (byte) 0x99;                    // ifeq
        writeU2(prefix, q, prefixLen - branchPos);    // 跳到前缀末尾
        q += 2;
        System.arraycopy(defaultReturn, 0, prefix, q, defaultReturn.length);
        q += defaultReturn.length;

        byte[] newCode = new byte[prefixLen + codeLength];
        System.arraycopy(prefix, 0, newCode, 0, prefixLen);
        System.arraycopy(body, codeStart, newCode, prefixLen, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + prefixLen);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + prefixLen);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + prefixLen);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesWithLeadingFrame(etEnd, codeLength, prefixLen);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + (withThis ? 4 : 3), 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + prefixLen + 32);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);
        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * HEAD 注入：先问 Hook 要一个替代返回值，拿到了就直接返回，否则继续执行原方法。
     *
     * 适合“原版 switch 只认几个内置实现，模组通过 Fabric 回调追加实现”的场景。
     * 例如 ClientTooltipComponent.create(TooltipComponent) 只认 BundleTooltip /
     * ActivePlayersTooltip，TACZ 的 GunTooltip 必须走 ClientTooltipComponentCallback，
     * 否则抛 Unknown TooltipComponent。
     *
     * <pre>
     *   aload_0
     *   invokestatic Hook.createClientTooltip(Object)Object
     *   astore_1
     *   aload_1
     *   nop / nop               ; 补齐到 4 的倍数
     *   ifnull L
     *   aload_1
     *   checkcast &lt;返回类型&gt;
     *   areturn
     * L: &lt;原方法字节码&gt;
     * </pre>
     *
     * 返回值必须是引用类型；L 正好是原方法第一条指令，由
     * rewriteAttributesWithLeadingFrame 补 same_frame。
     */
    public byte[] injectHeadObjectHook(String methodName, String methodDescriptor,
                                       String hookOwner, String hookName, String hookDesc,
                                       String returnTypeInternal) throws IOException {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        if (retDesc.isEmpty() || (retDesc.charAt(0) != 'L' && retDesc.charAt(0) != '[')) {
            throw new IllegalArgumentException("injectHeadObjectHook 只支持引用返回值: "
                    + methodName + methodDescriptor);
        }

        int hookIdx = addMethodRef(addClass(hookOwner), addNameAndType(hookName, hookDesc));
        int castIdx = addClass(returnTypeInternal);
        int baseLen = 1 + 3 + 1 + 1 + 3 + 1 + 3 + 1; // 14
        int prefixLen = ((baseLen + 3) / 4) * 4;      // 16
        byte[] prefix = new byte[prefixLen];
        int q = 0;
        prefix[q++] = (byte) ALOAD_0;
        prefix[q++] = (byte) INVOKESTATIC;
        writeU2(prefix, q, hookIdx);
        q += 2;
        prefix[q++] = 0x4C;                            // astore_1
        prefix[q++] = 0x2B;                            // aload_1
        while (q < prefixLen - 3 - 1 - 3 - 1) {
            prefix[q++] = (byte) NOP;
        }
        int branchPos = q;
        prefix[q++] = (byte) 0xC6;                     // ifnull
        writeU2(prefix, q, prefixLen - branchPos);
        q += 2;
        prefix[q++] = 0x2B;                            // aload_1
        prefix[q++] = (byte) 0xC0;                     // checkcast
        writeU2(prefix, q, castIdx);
        q += 2;
        prefix[q++] = (byte) ARETURN;

        byte[] newCode = new byte[prefixLen + codeLength];
        System.arraycopy(prefix, 0, newCode, 0, prefixLen);
        System.arraycopy(body, codeStart, newCode, prefixLen, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + prefixLen);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + prefixLen);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + prefixLen);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesWithLeadingFrame(etEnd, codeLength, prefixLen);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 1, 1));
        info.writeShort(Math.max(oldMaxLocals + 1, 1));
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + prefixLen + 32);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);
        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * HEAD 注入 + 原始方法参数 + {@code CallbackInfo}。处理方法签名形如
     * {@code (args..., CallbackInfo)} 或 {@code (Target, args..., CallbackInfo)}。
     *
     * <pre>
     *   ldc_w marker
     *   [aload_0]
     *   iconst_n / anewarray Object / [dup / index / xload / box / aastore]...
     *   new CallbackInfo / dup / invokespecial &lt;init&gt;
     *   invokestatic Hook.recordCallInfoArgs(String,Object,Object[],Object)Z
     *   nop...                  ; padding，必须在 ifeq 之前
     *   ifeq L
     *   &lt;default return&gt;
     * L:
     * </pre>
     *
     * 参数数组只装原方法的参数（不含 this / CallbackInfo）；处理方法要不要
     * 目标实例由注册阶段决定，注入点只负责把 this 压到数组之前。
     */
    public byte[] injectHeadCancelArgs(String methodName, String methodDescriptor,
                                       String marker, boolean withThis) throws IOException {
        int[] mi = findMethodInfo(methodName, methodDescriptor);
        if (mi == null) {
            return null;
        }
        boolean isStatic = (mi[2] & 0x0008) != 0;
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        String methodArgs = methodDescriptor.substring(1, methodDescriptor.indexOf(')'));
        List<String> argTypes = descriptorTypes(methodArgs);
        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        byte[] defaultReturn = defaultReturn(retDesc);

        ByteArrayOutputStream rawOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(rawOut);
        c.writeByte(LDC_W);
        c.writeShort(addString(marker));
        if (withThis) {
            c.writeByte(ALOAD_0);
        } else {
            // recordCallInfoArgs 的签名固定是 (String, Object target, Object[] args, Object info)。
            // 处理方法没有目标对象参数时，target 槽也要占位，否则参数错位、栈会少一项。
            c.writeByte(0x01);                        // aconst_null
        }
        pushInt(c, argTypes.size());
        c.writeByte(0xBD);                            // anewarray java/lang/Object
        c.writeShort(addClass("java/lang/Object"));
        int slot = isStatic ? 0 : 1;
        for (int i = 0; i < argTypes.size(); i++) {
            String t = argTypes.get(i);
            c.writeByte(0x59);                        // dup（数组）
            pushInt(c, i);
            switch (t.charAt(0)) {
                case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
            }
            c.writeByte(0x53);                        // aastore
        }
        c.writeByte(INVOKESTATIC);
        int hookDescIdx = addUtf8("(Ljava/lang/String;Ljava/lang/Object;[Ljava/lang/Object;)Z");
        c.writeShort(addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType("recordCallInfoArgs", utf8(hookDescIdx))));
        c.flush();
        byte[] raw = rawOut.toByteArray();

        int minLen = raw.length + 3 + defaultReturn.length;
        int prefixLen = ((minLen + 3) / 4) * 4;
        byte[] prefix = new byte[prefixLen];
        System.arraycopy(raw, 0, prefix, 0, raw.length);
        int q = raw.length;
        // padding 必须放在 ifeq 之前：放在 return 之后会被校验器当成死代码。
        while (q < prefixLen - 3 - defaultReturn.length) {
            prefix[q++] = (byte) NOP;
        }
        int branchPos = q;
        prefix[q++] = (byte) 0x99;                    // ifeq
        writeU2(prefix, q, prefixLen - branchPos);    // 跳到前缀末尾
        q += 2;
        System.arraycopy(defaultReturn, 0, prefix, q, defaultReturn.length);

        byte[] newCode = new byte[prefixLen + codeLength];
        System.arraycopy(prefix, 0, newCode, 0, prefixLen);
        System.arraycopy(body, codeStart, newCode, prefixLen, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + prefixLen);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + prefixLen);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + prefixLen);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesWithLeadingFrame(etEnd, codeLength, prefixLen);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        // 参数数组每个元素最多占 4 个槽（数组引用 + 下标 + long/double），
        // 再加 marker / this / CallbackInfo；这里给一个宽裕的上界。
        info.writeShort(Math.max(oldMaxStack + 8 + argTypes.size() * 3, 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + prefixLen + 32);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);
        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /**
     * HEAD 注入 + {@code CallbackInfoReturnable}：处理代码 cancel 之后，
     * 原方法体整段跳过，返回 {@code setReturnValue()} 设过的值；没设就按返回类型给零值。
     *
     * <pre>
     *   ldc_w marker
     *   [aload_0]
     *   new CallbackInfoReturnable / dup / invokespecial &lt;init&gt;
     *   invokestatic Hook.recordCallInfo(String,Object,Object)Z
     *   nop...                  ; padding，必须在 ifeq 之前
     *   ifeq L
     *   ldc_w 返回类型描述符
     *   invokestatic Hook.takeReturnValueX()X
     *   [checkcast 返回类型]
     *   xreturn
     * L:
     * </pre>
     */
    public byte[] injectHeadReturnable(String methodName, String methodDescriptor,
                                       String marker, boolean withThis) throws IOException {
        int[] code = locateCode(methodName, methodDescriptor);
        if (code == null) {
            return null;
        }
        int infoStart = code[0];
        int infoEnd = code[1];
        int oldMaxStack = u2(body, infoStart);
        int oldMaxLocals = u2(body, infoStart + 2);
        int codeLength = u4(body, infoStart + 4);
        int codeStart = infoStart + 8;

        String retDesc = methodDescriptor.substring(methodDescriptor.indexOf(')') + 1);
        if ("V".equals(retDesc)) {
            throw new IllegalArgumentException("CallbackInfoReturnable 不能用于 void 方法: "
                    + methodName + methodDescriptor);
        }
        String takeName = takeReturnName(retDesc);
        String takeDesc = takeReturnDesc(retDesc);
        boolean reference = retDesc.charAt(0) == 'L' || retDesc.charAt(0) == '[';
        int valueBytes = 3 + 3 + (reference ? 3 : 0) + 1;   // ldc + invokestatic + [checkcast] + xreturn
        int baseLen = 3 + (withThis ? 1 : 0) + 3 + 3 + valueBytes;
        int prefixLen = ((baseLen + 3) / 4) * 4;
        byte[] prefix = new byte[prefixLen];
        int q = 0;
        if (withThis) {
            prefix[q++] = (byte) ALOAD_0;
        }
        prefix[q++] = (byte) LDC_W;
        writeU2(prefix, q, addString(marker));
        q += 2;
        prefix[q++] = (byte) INVOKESTATIC;            // Hook.newCallbackInfoReturnableAndRecord...
        writeU2(prefix, q, addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(withThis ? "newCallbackInfoReturnableAndRecordWithThis"
                                : "newCallbackInfoReturnableAndRecord",
                        withThis ? "(Ljava/lang/String;Ljava/lang/Object;)Z"
                                : "(Ljava/lang/String;)Z")));
        q += 2;
        // padding 在 ifeq 之前：放在 return 之后会让校验器要求死代码位置也有帧。
        while (q < prefixLen - 3 - valueBytes) {
            prefix[q++] = (byte) NOP;
        }
        int branchPos = q;
        prefix[q++] = (byte) 0x99;                    // ifeq
        writeU2(prefix, q, prefixLen - branchPos);
        q += 2;
        prefix[q++] = (byte) LDC_W;                   // ldc_w 返回类型描述符
        writeU2(prefix, q, addString(retDesc));
        q += 2;
        prefix[q++] = (byte) INVOKESTATIC;            // Hook.takeReturnValueX()
        writeU2(prefix, q, addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(takeName, takeDesc)));
        q += 2;
        if (reference) {
            prefix[q++] = (byte) 0xC0;                // checkcast 返回类型
            writeU2(prefix, q, addClass(retDesc.charAt(0) == '['
                    ? retDesc : retDesc.substring(1, retDesc.length() - 1)));
            q += 2;
            prefix[q++] = (byte) 0xB0;                // areturn
        } else {
            prefix[q++] = (byte) switch (retDesc.charAt(0)) {
                case 'J' -> 0xAD;                     // lreturn
                case 'F' -> 0xAE;                     // freturn
                case 'D' -> 0xAF;                     // dreturn
                default -> 0xAC;                      // ireturn（含 boolean/byte/char/short）
            };
        }

        byte[] newCode = new byte[prefixLen + codeLength];
        System.arraycopy(prefix, 0, newCode, 0, prefixLen);
        System.arraycopy(body, codeStart, newCode, prefixLen, codeLength);

        int etStart = codeStart + codeLength;
        int etCount = u2(body, etStart);
        int etEnd = etStart + 2 + etCount * 8;
        byte[] newExceptionTable = new byte[2 + etCount * 8];
        writeU2(newExceptionTable, 0, etCount);
        for (int i = 0; i < etCount; i++) {
            int src = etStart + 2 + i * 8;
            int dst = 2 + i * 8;
            writeU2(newExceptionTable, dst, u2(body, src) + prefixLen);
            writeU2(newExceptionTable, dst + 2, u2(body, src + 2) + prefixLen);
            writeU2(newExceptionTable, dst + 4, u2(body, src + 4) + prefixLen);
            writeU2(newExceptionTable, dst + 6, u2(body, src + 6));
        }

        byte[] newAttributes = rewriteAttributesWithLeadingFrame(etEnd, codeLength, prefixLen);

        ByteArrayOutputStream infoOut = new ByteArrayOutputStream();
        DataOutputStream info = new DataOutputStream(infoOut);
        info.writeShort(Math.max(oldMaxStack + 3, 1));
        info.writeShort(oldMaxLocals);
        info.writeInt(newCode.length);
        info.write(newCode);
        info.write(newExceptionTable);
        info.write(newAttributes);
        info.flush();
        byte[] newInfo = infoOut.toByteArray();

        int lengthPos = infoStart - 4;
        ByteArrayOutputStream bodyOut = new ByteArrayOutputStream(body.length + prefixLen + 32);
        bodyOut.write(body, 0, lengthPos);
        bodyOut.write(new byte[]{(byte) (newInfo.length >> 24), (byte) (newInfo.length >> 16),
                (byte) (newInfo.length >> 8), (byte) newInfo.length}, 0, 4);
        bodyOut.write(newInfo);
        bodyOut.write(body, infoEnd, body.length - infoEnd);
        this.body = bodyOut.toByteArray();
        return toBytes();
    }

    /** Hook 里对应的取值方法名；返回类型决定拆箱方式。 */
    private static String takeReturnName(String retDesc) {
        return switch (retDesc.charAt(0)) {
            case 'Z' -> "takeReturnValueZ";
            case 'J' -> "takeReturnValueJ";
            case 'F' -> "takeReturnValueF";
            case 'D' -> "takeReturnValueD";
            case 'L', '[' -> "takeReturnValueL";
            default -> "takeReturnValueI";               // I/B/C/S
        };
    }

    private static String takeReturnDesc(String retDesc) {
        return switch (retDesc.charAt(0)) {
            case 'Z' -> "()Z";
            case 'J' -> "()J";
            case 'F' -> "()F";
            case 'D' -> "()D";
            case 'L', '[' -> "()Ljava/lang/Object;";
            default -> "()I";
        };
    }

    /** 方法返回类型的"零值 + return"指令。 */
    private static byte[] defaultReturn(String retDesc) {
        return switch (retDesc.charAt(0)) {
            case 'V' -> new byte[]{(byte) RETURN};
            case 'J' -> new byte[]{0x09, (byte) 0xAD};       // lconst_0 / lreturn
            case 'F' -> new byte[]{0x0B, (byte) 0xAE};       // fconst_0 / freturn
            case 'D' -> new byte[]{0x0E, (byte) 0xAF};       // dconst_0 / dreturn
            case 'L', '[' -> new byte[]{0x01, (byte) 0xB0};  // aconst_null / areturn
            default -> new byte[]{0x03, (byte) 0xAC};        // iconst_0 / ireturn
        };
    }

    /**
     * 缺方法时补一个 public 方法，方法体把 this 和全部引用参数直接转给
     * `mcbridge/agent/Hook` 的静态方法。用于 26.3 宿主缺失、但 Fabric API
     * 通过 mixin 声明在接口里的默认方法（典型是 AttachmentTarget）。
     *
     * <p>只支持引用参数和引用/布尔/整数返回值；当前调用点只有
     * AttachmentTarget#getAttached / setAttached / hasAttached。
     */
    public boolean addHookDelegateMethodIfMissing(String name, String descriptor,
                                                  String hookName, String hookDesc)
            throws IOException {
        if (methodFlags(name, descriptor) >= 0) {
            return false;
        }
        String args = descriptor.substring(1, descriptor.indexOf(')'));
        int argc = 0;
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == 'L' || c == '[') {
                argc++;
                while (i < args.length() && args.charAt(i) != ';') {
                    i++;
                }
            } else {
                throw new IllegalArgumentException("unsupported primitive arg in " + descriptor);
            }
        }
        if (argc > 3) {
            throw new IllegalArgumentException("too many args in " + descriptor);
        }
        String retDesc = descriptor.substring(descriptor.indexOf(')') + 1);
        byte retOp;
        switch (retDesc.charAt(0)) {
            case 'L', '[' -> retOp = (byte) 0xB0; // areturn
            case 'Z', 'I' -> retOp = (byte) 0xAC; // ireturn
            case 'V' -> retOp = (byte) 0xB1;      // return
            default -> throw new IllegalArgumentException("unsupported return " + descriptor);
        }
        int hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(hookName, hookDesc));
        byte[] code = new byte[1 + argc + 3 + 1];
        int p = 0;
        code[p++] = (byte) 0x2A;                 // aload_0 (this)
        for (int i = 0; i < argc; i++) {
            code[p++] = (byte) (0x2A + i + 1);   // aload_1..aload_3
        }
        code[p++] = (byte) 0xB8;                 // invokestatic
        code[p++] = (byte) (hookRef >> 8);
        code[p++] = (byte) hookRef;
        code[p] = retOp;

        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(descriptor);
        int codeIdx = addUtf8("Code");
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeShort(0x0001);                  // public
            out.writeShort(nameIdx);
            out.writeShort(descIdx);
            out.writeShort(1);                       // attributes_count
            out.writeShort(codeIdx);
            out.writeInt(12 + code.length);
            out.writeShort(argc + 1);                // max_stack
            out.writeShort(argc + 1);                // max_locals
            out.writeInt(code.length);
            out.write(code);
            out.writeShort(0);                       // exception_table_length
            out.writeShort(0);                       // attributes_count
            out.flush();
            appendMethod(bo.toByteArray());
            return true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 缺方法时补一个空的 public 方法：max_stack=0，方法体只有 return。
     * 用于 26.3 宿主缺失、但 Mod 编译期存在的 API（如
     * BlockEntityType.addValidBlock(Block)）。只保证链接不炸，不实现语义。
     */
    public boolean addVoidMethodIfMissing(String name, String descriptor) {
        if (methodFlags(name, descriptor) != -1) {
            return false;
        }
        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(descriptor);
        int codeIdx = addUtf8("Code");
        int locals = 1;
        String args = descriptor.substring(1, descriptor.indexOf(')'));
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (c == 'J' || c == 'D') {
                locals += 2;
            } else if (c == 'L' || c == '[') {
                locals++;
                while (i < args.length() && args.charAt(i) != ';') {
                    i++;
                }
            } else if (c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I' || c == 'F') {
                locals++;
            }
        }
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeShort(0x0001);                 // public
            out.writeShort(nameIdx);
            out.writeShort(descIdx);
            out.writeShort(1);                      // attributes_count
            out.writeShort(codeIdx);
            out.writeInt(13);                       // attribute_length: 2+2+4+1+2+2
            out.writeShort(0);                      // max_stack
            out.writeShort(locals);                 // max_locals
            out.writeInt(1);                        // code_length
            out.writeByte(RETURN);
            out.writeShort(0);                      // exception_table_length
            out.writeShort(0);                      // attributes_count
            out.flush();
            appendMethod(bo.toByteArray());
            return true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 补一个 public (I)V 方法，方法体调用 Hook.<hookName>(this, int)。 */
    public boolean addIntSetterIfMissing(String name, String hookName) throws IOException {
        String descriptor = "(I)V";
        if (methodFlags(name, descriptor) != -1) {
            return false;
        }
        int hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType(hookName, "(Ljava/lang/Object;I)V"));
        byte[] code = new byte[]{
                (byte) 0x2A,                  // aload_0
                (byte) 0x1B,                  // iload_1
                (byte) 0xB8,                  // invokestatic
                (byte) (hookRef >> 8), (byte) hookRef,
                (byte) 0xB1                   // return
        };
        int nameIdx = addUtf8(name);
        int descIdx = addUtf8(descriptor);
        int codeIdx = addUtf8("Code");
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(bo);
            out.writeShort(0x0001);              // public
            out.writeShort(nameIdx);
            out.writeShort(descIdx);
            out.writeShort(1);                   // attributes_count
            out.writeShort(codeIdx);
            out.writeInt(12 + code.length);
            out.writeShort(2);                   // max_stack
            out.writeShort(2);                   // max_locals (this + int)
            out.writeInt(code.length);
            out.write(code);
            out.writeShort(0);                   // exception_table_length
            out.writeShort(0);                   // attributes_count
            out.flush();
            appendMethod(bo.toByteArray());
            return true;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 在方法表末尾追加一条 method_info（插在 class attributes 之前）。 */
    private void appendMethod(byte[] methodInfo) {        int p = 6;                                   // access / this / super
        int ifaces = u2(body, p);
        p += 2 + ifaces * 2;
        int fields = u2(body, p);
        p += 2;
        for (int i = 0; i < fields; i++) {
            p = skipMember(p);
        }
        int countPos = p;
        int methodCount = u2(body, countPos);
        p += 2;
        for (int i = 0; i < methodCount; i++) {
            p = skipMember(p);
        }
        // p 指向 class attributes_count；新的方法就插在这里。
        byte[] grown = new byte[body.length + methodInfo.length];
        System.arraycopy(body, 0, grown, 0, p);
        System.arraycopy(methodInfo, 0, grown, p, methodInfo.length);
        System.arraycopy(body, p, grown, p + methodInfo.length, body.length - p);
        body = grown;
        writeU2(body, countPos, methodCount + 1);
    }

    /** 父类 internal name；Object 返回 null。 */
    public String superName() {
        return classInternal(u2(body, 4));
    }

    /** 当前类直接实现的接口（internal name）。 */
    public List<String> interfaceNames() {        int count = u2(body, 6);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String n = classInternal(u2(body, 8 + i * 2));
            if (n != null) {
                names.add(n);
            }
        }
        return names;
    }

    /** 往 interfaces[] 末尾追加一个接口；已经存在则不改。 */
    public byte[] addInterface(String internalName) throws IOException {
        if (interfaceNames().contains(internalName)) {
            return toBytes();
        }
        int count = u2(body, 6);
        int insert = 8 + count * 2;
        int idx = addClass(internalName);
        byte[] grown = new byte[body.length + 2];
        System.arraycopy(body, 0, grown, 0, insert);
        writeU2(grown, insert, idx);
        System.arraycopy(body, insert, grown, insert + 2, body.length - insert);
        writeU2(grown, 6, count + 1);
        this.body = grown;
        return toBytes();
    }

    private String classInternal(int classIdx) {
        if (classIdx <= 0 || classIdx >= entries.length) {
            return null;
        }
        Entry e = entries[classIdx];
        return e == null || e.tag != 7 ? null : utf8(u2(e.raw, 0));
    }

    /**
     * 给目标类补一个 mixin 接口方法的桥：
     * 方法体把 this 之外的参数装箱，调用 Hook.callMixin(mixinClass, name, desc, args)，
     * 由 Hook 反射到共享 mixin 实例上。这样 @Unique 字段和方法天然共享同一份状态。
     */
    public byte[] addMixinInterfaceBridge(String methodName, String methodDesc,
                                          String mixinClass) throws IOException {
        if (methodFlags(methodName, methodDesc) >= 0) {
            return toBytes();
        }
        String args = methodDesc.substring(1, methodDesc.indexOf(')'));
        String ret = methodDesc.substring(methodDesc.indexOf(')') + 1);
        List<String> argTypes = descriptorTypes(args);

        int nameIdx = addUtf8(methodName);
        int descIdx = addUtf8(methodDesc);
        int codeNameIdx = addUtf8("Code");
        int mixinIdx = addString(mixinClass);
        int methodNameIdx = addString(methodName);
        int methodDescIdx = addString(methodDesc);
        int hookRef = addMethodRef(addClass("mcbridge/agent/Hook"),
                addNameAndType("callMixin",
                        "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/Object;"));

        ByteArrayOutputStream codeOut = new ByteArrayOutputStream();
        DataOutputStream c = new DataOutputStream(codeOut);
        c.writeByte(ALOAD_0);                         // 目标对象：用来同步 @Shadow 字段
        c.writeByte(0x13); c.writeShort(mixinIdx);
        c.writeByte(0x13); c.writeShort(methodNameIdx);
        c.writeByte(0x13); c.writeShort(methodDescIdx);
        pushInt(c, argTypes.size());
        c.writeByte(0xBD); c.writeShort(addClass("java/lang/Object"));
        int slot = 1;
        for (int i = 0; i < argTypes.size(); i++) {
            String t = argTypes.get(i);
            c.writeByte(0x59); pushInt(c, i);
            switch (t.charAt(0)) {
                case 'J' -> { c.writeByte(0x16); c.writeByte(slot); box(c, "java/lang/Long", "(J)Ljava/lang/Long;"); slot += 2; }
                case 'D' -> { c.writeByte(0x18); c.writeByte(slot); box(c, "java/lang/Double", "(D)Ljava/lang/Double;"); slot += 2; }
                case 'F' -> { c.writeByte(0x17); c.writeByte(slot); box(c, "java/lang/Float", "(F)Ljava/lang/Float;"); slot += 1; }
                case 'L', '[' -> { c.writeByte(0x19); c.writeByte(slot); slot += 1; }
                case 'Z' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Boolean", "(Z)Ljava/lang/Boolean;"); slot += 1; }
                case 'B' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Byte", "(B)Ljava/lang/Byte;"); slot += 1; }
                case 'C' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Character", "(C)Ljava/lang/Character;"); slot += 1; }
                case 'S' -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Short", "(S)Ljava/lang/Short;"); slot += 1; }
                default -> { c.writeByte(0x15); c.writeByte(slot); box(c, "java/lang/Integer", "(I)Ljava/lang/Integer;"); slot += 1; }
            }
            c.writeByte(0x53);
        }
        c.writeByte(INVOKESTATIC); c.writeShort(hookRef);
        switch (ret.charAt(0)) {
            case 'V' -> { c.writeByte(0x57); c.writeByte(RETURN); }
            case 'L', '[' -> {
                c.writeByte(0xC0);
                c.writeShort(addClass(ret.startsWith("[") ? ret : ret.substring(1, ret.length() - 1)));
                c.writeByte(0xB0);
            }
            case 'J' -> { unboxLong(c); c.writeByte(0xAD); }
            case 'D' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Double")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Double"), addNameAndType("doubleValue", "()D"))); c.writeByte(0xAF); }
            case 'F' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Float")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Float"), addNameAndType("floatValue", "()F"))); c.writeByte(0xAE); }
            case 'Z' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Boolean")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Boolean"), addNameAndType("booleanValue", "()Z"))); c.writeByte(0xAC); }
            case 'B' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Byte")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Byte"), addNameAndType("byteValue", "()B"))); c.writeByte(0xAC); }
            case 'C' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Character")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Character"), addNameAndType("charValue", "()C"))); c.writeByte(0xAC); }
            case 'S' -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Short")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Short"), addNameAndType("shortValue", "()S"))); c.writeByte(0xAC); }
            default -> { c.writeByte(0xC0); c.writeShort(addClass("java/lang/Integer")); c.writeByte(0xB6); c.writeShort(addMethodRef(addClass("java/lang/Integer"), addNameAndType("intValue", "()I"))); c.writeByte(0xAC); }
        }
        c.flush();
        byte[] code = codeOut.toByteArray();

        ByteArrayOutputStream codeAttr = new ByteArrayOutputStream();
        DataOutputStream ca = new DataOutputStream(codeAttr);
        ca.writeShort(11);                            // max_stack
        ca.writeShort(Math.max(slot, 1));              // max_locals
        ca.writeInt(code.length);
        ca.write(code);
        ca.writeShort(0);                             // exception_table
        ca.writeShort(0);                             // attributes
        ca.flush();
        byte[] codeAttrBytes = codeAttr.toByteArray();

        ByteArrayOutputStream miOut = new ByteArrayOutputStream();
        DataOutputStream mi = new DataOutputStream(miOut);
        mi.writeShort(0x0001);                        // public
        mi.writeShort(nameIdx);
        mi.writeShort(descIdx);
        mi.writeShort(1);                             // one Code attribute
        mi.writeShort(codeNameIdx);
        mi.writeInt(codeAttrBytes.length);
        mi.write(codeAttrBytes);
        mi.flush();
        appendMethod(miOut.toByteArray());
        return toBytes();
    }

    private void unboxLong(DataOutputStream c) throws IOException {
        c.writeByte(0xC0); c.writeShort(addClass("java/lang/Long"));
        c.writeByte(0xB6);
        c.writeShort(addMethodRef(addClass("java/lang/Long"),
                addNameAndType("longValue", "()J")));
    }

    /** 方法的 access_flags；没有这个方法时返回 -1。 */
    public int methodFlags(String methodName, String methodDescriptor) {        int p = 6;
        int ifaceCount = u2(body, p);
        p += 2 + ifaceCount * 2;
        int fieldCount = u2(body, p);
        p += 2;
        for (int i = 0; i < fieldCount; i++) {
            p = skipMember(p);
        }
        int methodCount = u2(body, p);
        p += 2;
        for (int i = 0; i < methodCount; i++) {
            int flags = u2(body, p);
            if (methodName.equals(utf8(u2(body, p + 2)))
                    && methodDescriptor.equals(utf8(u2(body, p + 4)))) {
                return flags;
            }
            p = skipMember(p);
        }
        return -1;
    }

    /** 一条指令的字节长度；tableswitch/lookupswitch 依赖它自己在方法内的偏移。 */
    private int instructionLength(int p, int codeStart, int codeLength) {
        int op = body[p] & 0xFF;
        switch (op) {
            case 0x10: case 0x12: case 0x15: case 0x16: case 0x17: case 0x18: case 0x19:
            case 0x36: case 0x37: case 0x38: case 0x39: case 0x3A: case 0xA9: case 0xBC:
                return 2;
            case 0x11: case 0x13: case 0x14: case 0x84:
            case 0x99: case 0x9A: case 0x9B: case 0x9C: case 0x9D: case 0x9E: case 0x9F:
            case 0xA0: case 0xA1: case 0xA2: case 0xA3: case 0xA4: case 0xA5: case 0xA6:
            case 0xA7: case 0xA8:
            case 0xB2: case 0xB3: case 0xB4: case 0xB5: case 0xB6: case 0xB7: case 0xB8:
            case 0xBB: case 0xBD: case 0xC0: case 0xC1: case 0xC6: case 0xC7:
                return 3;
            case 0xC5:
                return 4;
            case 0xB9: case 0xBA: case 0xC8: case 0xC9:
                return 5;
            case 0xC4: { // wide
                int nxt = body[p + 1] & 0xFF;
                return nxt == 0x84 ? 6 : 4;
            }
            case 0xAA: { // tableswitch
                int pad = (4 - ((p - codeStart + 1) % 4)) % 4;
                int q = p + 1 + pad;
                int low = s4(body, q + 4);
                int high = s4(body, q + 8);
                return 1 + pad + 12 + (high - low + 1) * 4;
            }
            case 0xAB: { // lookupswitch
                int pad = (4 - ((p - codeStart + 1) % 4)) % 4;
                int q = p + 1 + pad;
                int pairs = s4(body, q + 4);
                return 1 + pad + 8 + pairs * 8;
            }
            default:
                break;
        }
        if (op >= 0x00 && op <= 0x3F) return 1;
        if (op >= 0x40 && op <= 0x83) return 1;
        if (op >= 0x85 && op <= 0x98) return 1;
        if (op >= 0xAC && op <= 0xB1) return 1;
        if (op == 0xBE || op == 0xBF || op == 0xC2 || op == 0xC3) return 1;
        if (op >= 0xCA && op <= 0xFF) return 1;
        return -1;
    }

    private static int s4(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private byte[] rewriteAttributes(int start, int oldCodeLength) throws IOException {
        return rewriteAttributes(start, oldCodeLength, INJECT_LEN);
    }

    /**
     * 可取消 HEAD 的 Code 属性：除了按 shift 平移原属性，还要保证 ifeq 的目标
     * （prefix 末尾）有 StackMap 帧 —— 这是 JVM 对分支目标的硬要求，少了就是
     * "Expecting a stackmap frame at branch target"。
     *
     * 做法：在原 StackMapTable 前面补一个 same_frame(L)，原表的帧相对位置不变。
     * 原表不存在时就新建一张只含这一帧的表。
     */
    private byte[] rewriteAttributesWithLeadingFrame(int start, int oldCodeLength, int frameOffset)
            throws IOException {
        int attrCount = u2(body, start);
        int scan = start + 2;
        boolean hasStackMap = false;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, scan);
            int len = u4(body, scan + 2);
            if ("StackMapTable".equals(utf8(nameIdx))) {
                hasStackMap = true;
            }
            scan += 6 + len;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(attrCount + (hasStackMap ? 0 : 1));

        int q = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, q);
            int len = u4(body, q + 2);
            int infoStart = q + 6;
            String name = utf8(nameIdx);

            if ("StackMapTable".equals(name)) {
                int first = firstFrameOffset(infoStart);
                byte[] table;
                if (first == 0) {
                    // 原方法 0 号位置已经有帧；平移 L 之后它正好落在分支目标 L 上，
                    // 不需要再补帧，也不能补（同偏移两帧非法）。
                    table = shiftStackMap(infoStart, len, frameOffset);
                } else if (first < 0) {
                    // 原表为空：只需要分支目标这一帧。
                    ByteArrayOutputStream sm = new ByteArrayOutputStream(4);
                    DataOutputStream smOut = new DataOutputStream(sm);
                    smOut.writeShort(1);
                    writeLeadingFrame(smOut, frameOffset);
                    smOut.flush();
                    table = sm.toByteArray();
                } else {
                    // 原首帧 F0>0：补一个 L 帧后，原首帧的 delta 必须是 F0-1
                    // （offset = prev + delta + 1）。后续帧的相对 delta 不变。
                    table = shiftStackMap(infoStart, len, frameOffset);
                    setFirstFrameDelta(table, first - 1);
                    ByteArrayOutputStream sm = new ByteArrayOutputStream(table.length + 4);
                    DataOutputStream smOut = new DataOutputStream(sm);
                    smOut.writeShort(u2(table, 0) + 1);
                    writeLeadingFrame(smOut, frameOffset);
                    smOut.write(table, 2, table.length - 2);
                    smOut.flush();
                    table = sm.toByteArray();
                }
                d.writeShort(nameIdx);
                d.writeInt(table.length);
                d.write(table);
            } else if ("LineNumberTable".equals(name)) {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(shiftLineNumbers(infoStart, len, frameOffset));
            } else if ("LocalVariableTable".equals(name)
                    || "LocalVariableTypeTable".equals(name)) {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(shiftLocalVariables(infoStart, len, oldCodeLength, frameOffset));
            } else {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(body, infoStart, len);
            }
            q = infoStart + len;
        }

        if (!hasStackMap) {
            int nameIdx = addUtf8("StackMapTable");
            ByteArrayOutputStream sm = new ByteArrayOutputStream(4);
            DataOutputStream smOut = new DataOutputStream(sm);
            smOut.writeShort(1);
            writeLeadingFrame(smOut, frameOffset);
            smOut.flush();
            d.writeShort(nameIdx);
            d.writeInt(sm.size());
            d.write(sm.toByteArray());
        }

        d.flush();
        return out.toByteArray();
    }

    private static void writeLeadingFrame(DataOutputStream d, int offset) throws IOException {
        if (offset <= 63) {
            d.writeByte(offset);
        } else {
            d.writeByte(251);                         // same_frame_extended
            d.writeShort(offset);
        }
    }

    /** 原 StackMapTable 的第一个帧的绝对偏移；空表返回 -1。 */
    private int firstFrameOffset(int start) {
        if (u2(body, start) == 0) {
            return -1;
        }
        int p = start + 2;
        int type = body[p] & 0xFF;
        if (type <= 63) {
            return type;
        }
        if (type <= 127) {
            return type - 64;
        }
        if (type >= 247) {
            return u2(body, p + 1);
        }
        return -1;
    }

    /** 改首帧的 offset_delta；保留后面的 verification_type_info 原样。 */
    private static void setFirstFrameDelta(byte[] table, int newDelta) {
        int p = 2;
        int type = table[p] & 0xFF;
        if (type <= 63) {
            table[p] = (byte) newDelta;               // newDelta 必然 <= 63
        } else if (type <= 127) {
            table[p] = (byte) (64 + newDelta);        // newDelta 必然 <= 63
        } else {
            writeU2(table, p + 1, newDelta);
        }
    }

    private byte[] rewriteAttributes(int start, int oldCodeLength, int shift) throws IOException {
        int attrCount = u2(body, start);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(attrCount);

        int q = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, q);
            int len = u4(body, q + 2);
            int infoStart = q + 6;
            int infoEnd = infoStart + len;
            String name = utf8(nameIdx);

            if ("LineNumberTable".equals(name)) {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(shiftLineNumbers(infoStart, len, shift));
            } else if ("StackMapTable".equals(name)) {
                byte[] shifted = shiftStackMap(infoStart, len, shift);
                d.writeShort(nameIdx);
                d.writeInt(shifted.length);
                d.write(shifted);
            } else if ("LocalVariableTable".equals(name)
                    || "LocalVariableTypeTable".equals(name)) {
                // HEAD 插在最前面，整段字节码都后移了 shift，
                // 所以变量表里每个 start_pc 都必须跟着移，否则指向的就不是原来那条指令。
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(shiftLocalVariables(infoStart, len, oldCodeLength, shift));
            } else {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(body, infoStart, len);
            }
            q = infoEnd;
        }
        d.flush();
        return out.toByteArray();
    }

    /**
     * 插点在方法中间的版本：只平移跨过插点的偏移。
     *
     * StackMapTable 直接原样搬 —— 调用方保证所有栈帧都在插点之前（TAIL 贴着末尾）。
     * 这是 TAIL 能成立的关键便宜：帧的 offset 是增量编码，前段的增量不变，
     * 后段根本没有帧，于是整张表一个字节都不用动。
     */
    private byte[] rewriteAttributesAt(int start, int insertPos, int oldCodeLength,
                                       boolean shiftStack) throws IOException {
        int attrCount = u2(body, start);

        // 先数一遍要保留几个。LocalVariableTable / LocalVariableTypeTable 整条丢掉：
        // 它们是可选调试属性，而"作用域刚好覆盖到方法尾"的条目在 code_length 变长之后
        // 会被 ClassFileLoadHook 路径拒成 Illegal local variable table length ——
        // 同一份字节走 -Xverify:all 的 defineClass 却是好的，这个分歧已经踩了两次
        // （Bootstrap.bootStrap 86、LanguageManager 195）。丢掉的代价只是注入过的
        // 方法在调试器里看不到局部变量名，换来的是任何方法都能安全 TAIL。
        int keep = 0;
        int scan = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, scan);
            int len = u4(body, scan + 2);
            String name = utf8(nameIdx);
            if (!"LocalVariableTable".equals(name) && !"LocalVariableTypeTable".equals(name)) {
                keep++;
            }
            scan += 6 + len;
        }

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(keep);

        int q = start + 2;
        for (int i = 0; i < attrCount; i++) {
            int nameIdx = u2(body, q);
            int len = u4(body, q + 2);
            int infoStart = q + 6;
            String name = utf8(nameIdx);

            if ("LineNumberTable".equals(name)) {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(shiftLineNumbersAt(infoStart, len, insertPos));
            } else if ("LocalVariableTable".equals(name)
                    || "LocalVariableTypeTable".equals(name)) {
                // 丢掉，见上面。插点之后的 LineNumberTable 已经平移过，
                // StackMapTable 原样搬 —— 调用方保证所有帧都在插点之前。
            } else if (shiftStack && "StackMapTable".equals(name)) {
                int[] offs = new int[]{insertPos};
                byte[] fixed = remapStackMapMulti(infoStart, len, offs);
                d.writeShort(nameIdx);
                d.writeInt(fixed.length);
                d.write(fixed);
            } else {
                d.writeShort(nameIdx);
                d.writeInt(len);
                d.write(body, infoStart, len);
            }
            q = infoStart + len;
        }
        d.flush();
        return out.toByteArray();
    }

    private byte[] shiftLineNumbersAt(int start, int len, int insertPos) {
        byte[] out = new byte[len];
        int count = u2(body, start);
        writeU2(out, 0, count);
        for (int i = 0; i < count; i++) {
            int src = start + 2 + i * 4;
            int dst = 2 + i * 4;
            int pc = u2(body, src);
            writeU2(out, dst, pc >= insertPos ? pc + INJECT_LEN : pc);
            writeU2(out, dst + 2, u2(body, src + 2));
        }
        return out;
    }

    private byte[] shiftLocalVariablesAt(int start, int len, int insertPos, int oldCodeLength) {
        byte[] out = new byte[len];
        int count = u2(body, start);
        writeU2(out, 0, count);
        for (int i = 0; i < count; i++) {
            int src = start + 2 + i * 10;
            int dst = 2 + i * 10;
            if (dst + 10 > out.length) {
                break;
            }
            int startPc = u2(body, src);
            int length = u2(body, src + 2);
            if (startPc == 0) {
                writeU2(out, dst, 0);
                boolean reachesEnd = length == oldCodeLength;
                writeU2(out, dst + 2, reachesEnd ? length + INJECT_LEN : length);
            } else {
                writeU2(out, dst, startPc >= insertPos ? startPc + INJECT_LEN : startPc);
                writeU2(out, dst + 2, length);
            }
            writeU2(out, dst + 4, u2(body, src + 4));
            writeU2(out, dst + 6, u2(body, src + 6));
            writeU2(out, dst + 8, u2(body, src + 8));
        }
        return out;
    }

    /**
     * LocalVariableTable / LocalVariableTypeTable 的偏移修正。
     *
     * 条目结构：start_pc(u2) length(u2) name(u2) descriptor(u2) index(u2)，10 字节一条。
     * 规则两条：
     *   · start_pc == 0 的变量从方法第一条指令开始，注入序列也在开头，所以仍是 0；
     *     但如果它原本一直覆盖到方法末尾，length 要跟着加长，否则作用域就短了一截。
     *   · start_pc > 0 的变量整体后移注入长度，length 不变。
     */
    private byte[] shiftLocalVariables(int start, int len, int oldCodeLength) {
        return shiftLocalVariables(start, len, oldCodeLength, INJECT_LEN);
    }

    private byte[] shiftLocalVariables(int start, int len, int oldCodeLength, int shift) {
        byte[] out = new byte[len];
        int count = u2(body, start);
        writeU2(out, 0, count);
        for (int i = 0; i < count; i++) {
            int src = start + 2 + i * 10;
            int dst = 2 + i * 10;
            if (dst + 10 > out.length) {
                break;
            }
            int startPc = u2(body, src);
            int length = u2(body, src + 2);
            if (startPc == 0) {
                writeU2(out, dst, 0);
                boolean reachesEnd = startPc + length == oldCodeLength;
                writeU2(out, dst + 2, reachesEnd ? length + shift : length);
            } else {
                writeU2(out, dst, startPc + shift);
                writeU2(out, dst + 2, length);
            }
            writeU2(out, dst + 4, u2(body, src + 4));
            writeU2(out, dst + 6, u2(body, src + 6));
            writeU2(out, dst + 8, u2(body, src + 8));
        }
        return out;
    }

    /** LineNumberTable 里所有 start_pc 平移。 */
    private byte[] shiftLineNumbers(int start, int len) {
        return shiftLineNumbers(start, len, INJECT_LEN);
    }

    private byte[] shiftLineNumbers(int start, int len, int shift) {
        byte[] out = new byte[len];
        int count = u2(body, start);
        writeU2(out, 0, count);
        for (int i = 0; i < count; i++) {
            int src = start + 2 + i * 4;
            int dst = 2 + i * 4;
            writeU2(out, dst, u2(body, src) + shift);
            writeU2(out, dst + 2, u2(body, src + 2));
        }
        return out;
    }

    private byte[] shiftStackMap(int start, int len) throws IOException {
        return shiftStackMap(start, len, INJECT_LEN);
    }

    private byte[] shiftStackMap(int start, int len, int shift) throws IOException {
        int count = u2(body, start);
        ByteArrayOutputStream out = new ByteArrayOutputStream(len + 8);
        DataOutputStream d = new DataOutputStream(out);
        d.writeShort(count);

        int p = start + 2;
        for (int i = 0; i < count; i++) {
            int frameType = body[p] & 0xFF;

            if (i == 0) {
                // 第一个帧：绝对偏移，整体后移
                if (frameType <= 63) {
                    int delta = frameType + shift;
                    if (delta <= 63) {
                        d.writeByte(delta);
                        p += 1;
                    } else {
                        d.writeByte(251);                 // same_frame_extended
                        d.writeShort(delta);
                        p += 1;
                    }
                } else if (frameType <= 127) {
                    int delta = (frameType - 64) + shift;
                    d.writeByte(247);                     // same_locals_1_stack_item_extended
                    d.writeShort(delta);
                    p = copyVerificationType(d, p + 1, shift);   // stack_type 可能是 3 字节
                } else if (frameType == 247) {
                    d.writeByte(247);
                    d.writeShort(u2(body, p + 1) + shift);
                    p = copyVerificationType(d, p + 3, shift);
                } else {
                    // 248-255 都带 u2 offset_delta，结构各异，逐类抄
                    p = copyFrameWithDelta(d, frameType, p, true, shift);
                }
            } else {
                p = copyFrameWithDelta(d, frameType, p, false, shift);
            }
        }
        d.flush();
        return out.toByteArray();
    }

    /**
     * 复制一个 verification_type_info。
     *
     * 它是变长的：
     *   tag 0..6  —— Top / Integer / Float / Double / Long / Null / UninitializedThis，1 字节
     *   tag 7     —— Object_variable_info，后面跟 u2 常量池下标，共 3 字节
     *   tag 8     —— Uninitialized_variable_info，后面跟 u2 offset，共 3 字节
     *
     * 早先按 1 字节处理，真实类里一遇到 Object 类型就整帧错位，
     * 表现为 "StackMapTable format error: access beyond the end of attribute"。
     */
    private int copyVerificationType(DataOutputStream d, int p) throws IOException {
        return copyVerificationType(d, p, INJECT_LEN);
    }

    private int copyVerificationType(DataOutputStream d, int p, int shift) throws IOException {
        int tag = body[p] & 0xFF;
        d.writeByte(tag);
        if (tag == 7) {
            d.writeShort(u2(body, p + 1));
            return p + 3;
        }
        if (tag == 8) {
            // Uninitialized_variable_info 的 offset 指向对应的 new 指令。
            // 注入在方法开头，所有 new 都后移了，所以这个 offset 也要跟着加。
            d.writeShort(u2(body, p + 1) + shift);
            return p + 3;
        }
        return p + 1;
    }

    /** 原样复制一个帧；first 为 true 时给它的 offset_delta 加注入长度。 */
    private int copyFrameWithDelta(DataOutputStream d, int frameType, int p, boolean first)
            throws IOException {
        return copyFrameWithDelta(d, frameType, p, first, INJECT_LEN);
    }

    private int copyFrameWithDelta(DataOutputStream d, int frameType, int p, boolean first, int shift)
            throws IOException {
        if (frameType <= 63) {                        // same_frame
            d.writeByte(first ? Math.min(frameType + shift, 63) : frameType);
            return p + 1;
        }
        if (frameType <= 127) {                       // same_locals_1_stack_item
            d.writeByte(frameType);
            return copyVerificationType(d, p + 1, shift);
        }
        if (frameType < 247) {                        // 保留类型
            d.writeByte(frameType);
            return p + 1;
        }
        if (frameType == 247) {                       // same_locals_1_stack_item_extended
            d.writeByte(247);
            d.writeShort(u2(body, p + 1) + (first ? shift : 0));
            return copyVerificationType(d, p + 3, shift);
        }
        if (frameType >= 248 && frameType <= 250) {   // chop_frame
            d.writeByte(frameType);
            d.writeShort(u2(body, p + 1) + (first ? shift : 0));
            return p + 3;
        }
        if (frameType == 251) {                       // same_frame_extended
            d.writeByte(251);
            d.writeShort(u2(body, p + 1) + (first ? shift : 0));
            return p + 3;
        }
        if (frameType >= 252 && frameType <= 254) {   // append_frame
            d.writeByte(frameType);
            d.writeShort(u2(body, p + 1) + (first ? shift : 0));
            int q = p + 3;
            for (int k = 0; k < frameType - 251; k++) {
                q = copyVerificationType(d, q, shift);
            }
            return q;
        }
        // 255 full_frame
        d.writeByte(255);
        d.writeShort(u2(body, p + 1) + (first ? shift : 0));
        int q = p + 3;
        int locals = u2(body, q);
        d.writeShort(locals);
        q += 2;
        for (int k = 0; k < locals; k++) {
            q = copyVerificationType(d, q, shift);
        }
        int stack = u2(body, q);
        d.writeShort(stack);
        q += 2;
        for (int k = 0; k < stack; k++) {
            q = copyVerificationType(d, q, shift);
        }
        return q;
    }

    // ---------------------------------------------------------------- 输出

    public byte[] toBytes() throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(body.length + 512);
        DataOutputStream out = new DataOutputStream(bos);

        out.write(header);
        out.writeShort(cpCount);

        for (int i = 1; i < cpCount; i++) {
            Entry e = entries[i];
            if (e == null) {
                continue;
            }
            out.writeByte(e.tag);
            if (e.tag == 1) {
                out.writeUTF(e.utf8);
            } else {
                out.write(e.raw);
            }
        }

        out.write(body);
        out.flush();
        return bos.toByteArray();
    }

    // ---------------------------------------------------------------- 工具

    private static int u2(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int u4(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16)
                | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void writeU2(byte[] b, int p, int v) {
        b[p] = (byte) (v >> 8);
        b[p + 1] = (byte) v;
    }

    private static String decodeModifiedUtf8(byte[] b, int off, int len) {
        StringBuilder sb = new StringBuilder(len);
        int i = off;
        int end = off + len;
        while (i < end) {
            int c = b[i] & 0xFF;
            if (c < 0x80) {
                sb.append((char) c);
                i += 1;
            } else if (c < 0xE0) {
                sb.append((char) (((c & 0x1F) << 6) | (b[i + 1] & 0x3F)));
                i += 2;
            } else {
                sb.append((char) (((c & 0x0F) << 12) | ((b[i + 1] & 0x3F) << 6) | (b[i + 2] & 0x3F)));
                i += 3;
            }
        }
        return sb.toString();
    }

    private static final class Entry {
        final int tag;
        final byte[] raw;
        String utf8;

        Entry(int tag, byte[] raw, String utf8) {
            this.tag = tag;
            this.raw = raw;
            this.utf8 = utf8;
        }
    }
}
