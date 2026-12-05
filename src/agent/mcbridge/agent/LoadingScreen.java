package mcbridge.agent;

import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Forge 风格的早期加载页：在 Minecraft 主窗口出现之前先显示一个独立小窗，
 * 展示当前阶段、进度、模组数量和内存占用。它不依赖 Minecraft / GLFW，
 * 由 agent 在 premain 阶段直接拉起 Swing。
 *
 * <p>关闭方式：{@link #finishAndClose(String)} 由 client-init 钩子调用，
 * 也可以用 -Dmcbridge.splash=0 完全关闭。</p>
 */
public final class LoadingScreen {

    private static final Object LOCK = new Object();
    private static volatile LoadingScreen instance;
    private static volatile int progress;
    private static volatile String status = "Starting ModWeft";
    private static volatile String detail = "Preparing agent";
    private static final Deque<String> LOGS = new ArrayDeque<>();
    private static final long STARTED_AT = System.currentTimeMillis();
    private static volatile boolean finishing;
    private static volatile boolean watcherStarted;
    private static volatile boolean titleReady;
    private static volatile boolean titleFrameReady;
    private static volatile long titleReadyAt;

    private final JWindow window;
    private final Panel panel;
    private final Timer timer;
    private volatile boolean disposed;

    private LoadingScreen() {
        window = new JWindow();
        window.setName("ModWeft Loading");
        window.setBackground(new Color(0x0D1017));
        window.setAlwaysOnTop(true);
        window.setAutoRequestFocus(false);
        window.setFocusableWindowState(false);

        panel = new Panel();
        window.setContentPane(panel);
        window.setSize(760, 460);
        center(window);
        boolean fade = setOpacity(window, 0f);
        window.setVisible(true);
        window.toFront();
        if (fade) {
            fadeTo(window, 0f, 1f, 240);
        }
        System.out.println("[splash] shown 760x460" + (fade ? " (fade-in)" : ""));

        timer = new Timer(60, e -> panel.repaint());
        timer.setCoalesce(true);
        timer.start();

        Runtime.getRuntime().addShutdownHook(new Thread(this::dispose, "ModWeft-Splash-Shutdown"));
    }

    public static void start() {
        if (instance != null || finishing) {
            return;
        }
        if (!Boolean.parseBoolean(System.getProperty("mcbridge.splash", "false"))) {
            return;
        }
        if (GraphicsEnvironment.isHeadless()) {
            return;
        }
        try {
            // invokeAndWait 保证窗口在继续扫模组之前已经可见；失败也只影响外观。
            SwingUtilities.invokeAndWait(() -> {
                synchronized (LOCK) {
                    if (instance == null) {
                        instance = new LoadingScreen();
                    }
                }
            });
        } catch (Throwable t) {
            System.out.println("[splash] unavailable: " + t);
        }
    }

    public static int progress() {
        return progress;
    }

    public static String status() {
        return status;
    }

    public static String detail() {
        return detail;
    }

    public static void update(int percent, String newStatus, String newDetail) {
        progress = Math.max(progress, Math.max(0, Math.min(100, percent)));
        if (newStatus != null && !newStatus.isBlank()) {
            status = newStatus;
        }
        if (newDetail != null) {
            detail = newDetail;
        }
        repaintLater();
    }

    public static void log(String line) {
        if (line == null || line.isBlank()) {
            return;
        }
        synchronized (LOGS) {
            LOGS.addLast(line);
            while (LOGS.size() > 4) {
                LOGS.removeFirst();
            }
        }
        repaintLater();
    }

    /** 进度到 100%；等 Minecraft 窗口和标题界面/世界真正出现后再关闭。 */
    public static void finishAndClose(String message) {
        update(100, message == null ? "Ready" : message, "Minecraft is starting");
        finishing = true;
        LoadingScreen local = instance;
        if (local == null || watcherStarted) {
            return;
        }
        watcherStarted = true;
        int hold = Integer.getInteger("mcbridge.splash.hold", 450);
        Thread t = new Thread(() -> {
            long deadline = System.currentTimeMillis() + 90_000L;
            while (System.currentTimeMillis() < deadline) {
                if (gameReady()) {
                    break;
                }
                if (titleReady && !titleFrameReady) {
                    update(100, "Starting Minecraft", "waiting for first frame");
                } else if (!titleReady) {
                    update(100, "Waiting for Minecraft", "game window / title screen");
                }
                try {
                    Thread.sleep(120L);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            try {
                Thread.sleep(Math.max(0, hold));
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            fadeOutAndDispose(local);
        }, "ModWeft-Splash-Close");
        t.setDaemon(true);
        t.start();
    }

    /** TitleScreen.init 的钩子：标题界面已经构造完成。 */
    public static void titleReady() {
        titleReady = true;
        titleReadyAt = System.currentTimeMillis();
        System.out.println("[splash] title screen ready");
        finishAndClose("Ready");
    }

    /** TitleScreen.extractRenderState 的钩子：标题界面已经画出第一帧。 */
    public static void titleFrameReady() {
        if (!titleFrameReady) {
            titleFrameReady = true;
            update(100, "Minecraft ready", "title screen is live — fading into the game");
            System.out.println("[splash] title screen first frame");
        }
    }

    private static boolean gameReady() {
        if (titleFrameReady) {
            return true;
        }
        // 第一帧钩子没装上时，标题 init 后给 4 秒渲染窗口；不能让加载页无限等。
        if (titleReady && System.currentTimeMillis() - titleReadyAt > 4000L) {
            return true;
        }
        try {
            Class<?> mcClass = Class.forName("net.minecraft.client.Minecraft", false,
                    ClassLoader.getSystemClassLoader());
            Object mc = mcClass.getMethod("getInstance").invoke(null);
            if (mc == null) {
                return false;
            }
            Object window = mcClass.getMethod("getWindow").invoke(mc);
            if (window == null) {
                return false;
            }
            try {
                return mcClass.getField("level").get(mc) != null;
            } catch (NoSuchFieldException ignored) {
                return false;
            }
        } catch (Throwable t) {
            return false;
        }
    }

    public static void closeNow() {
        LoadingScreen local = instance;
        if (local != null) {
            local.dispose();
        }
    }

    private static boolean setOpacity(java.awt.Window window, float opacity) {
        try {
            window.setOpacity(Math.max(0f, Math.min(1f, opacity)));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 20ms 一步的原生窗口透明度动画；不支持 PERPIXEL/TRANSLUCENT 时直接跳过。 */
    private static void fadeTo(java.awt.Window window, float from, float to, int millis) {
        int steps = Math.max(1, millis / 20);
        for (int i = 1; i <= steps; i++) {
            float value = from + (to - from) * i / steps;
            if (!setOpacity(window, value)) {
                return;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private static void fadeOutAndDispose(LoadingScreen local) {
        if (!local.disposed) {
            System.out.println("[splash] fade-out");
            int fade = Integer.getInteger("mcbridge.splash.fade", 420);
            fadeTo(local.window, 1f, 0f, Math.max(0, fade));
        }
        local.dispose();
    }

    private static void repaintLater() {
        LoadingScreen local = instance;
        if (local != null) {
            SwingUtilities.invokeLater(local.panel::repaint);
        }
    }

    private void dispose() {
        if (disposed) {
            return;
        }
        disposed = true;
        timer.stop();
        window.setVisible(false);
        window.dispose();
        System.out.println("[splash] closed");
        synchronized (LOCK) {
            if (instance == this) {
                instance = null;
            }
        }
    }

    private static void center(JWindow window) {
        try {
            java.awt.Rectangle bounds = GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .getMaximumWindowBounds();
            window.setLocation(bounds.x + (bounds.width - window.getWidth()) / 2,
                    bounds.y + (bounds.height - window.getHeight()) / 2);
        } catch (Throwable t) {
            java.awt.Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
            window.setLocation((screen.width - window.getWidth()) / 2,
                    (screen.height - window.getHeight()) / 2);
        }
    }

    private static final class Panel extends JPanel {
        private static final Color BG_TOP = new Color(0x1B2230);
        private static final Color BG_BOTTOM = new Color(0x0D1017);
        private static final Color CARD = new Color(0x151B26);
        private static final Color LINE = new Color(0x2A3546);
        private static final Color TEXT = new Color(0xEAF2FF);
        private static final Color MUTED = new Color(0x8493AA);
        private static final Color ACCENT = new Color(0x67D4FF);
        private static final Color ACCENT_2 = new Color(0x8B7CFF);
        private static final Color OK = new Color(0x69E2A0);

        Panel() {
            setOpaque(true);
            setBackground(BG_BOTTOM);
            setDoubleBuffered(true);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                        RenderingHints.VALUE_ANTIALIAS_ON);
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                        RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

                int w = getWidth();
                int h = getHeight();
                g.setPaint(new GradientPaint(0, 0, BG_TOP, 0, h, BG_BOTTOM));
                g.fillRect(0, 0, w, h);

                // 斜向网格，让背景不像一块纯色；缓慢移动制造“加载中”的生命感
                g.setComposite(AlphaComposite.SrcOver.derive(0.06f));
                g.setColor(new Color(0x9FC8FF));
                int shift = (int) ((System.currentTimeMillis() / 80L) % 34L);
                for (int x = -h - shift; x < w + 34; x += 34) {
                    g.drawLine(x, 0, x + h, h);
                }
                g.setComposite(AlphaComposite.SrcOver);

                drawHeader(g, w);
                drawProgress(g, w);
                drawDetails(g, w);
                drawLog(g, w, h);
                drawFooter(g, w, h);
            } finally {
                g.dispose();
            }
        }

        private void drawHeader(Graphics2D g, int w) {
            int x = 42;
            int y = 38;
            int size = 64;

            g.setPaint(new GradientPaint(x, y, ACCENT, x + size, y + size, ACCENT_2));
            g.fill(new RoundRectangle2D.Float(x, y, size, size, 16, 16));
            g.setColor(new Color(0x0E1420));
            g.setFont(new Font("Segoe UI", Font.BOLD, 25));
            drawCentered(g, "MW", x, y, size, size);

            // 绕着 Logo 转的三段弧；不抢文字，只让静止页面持续有运动
            long tick = System.currentTimeMillis();
            g.setStroke(new BasicStroke(2f));
            g.setComposite(AlphaComposite.SrcOver.derive(0.55f));
            int ring = size + 14;
            for (int i = 0; i < 3; i++) {
                g.setColor(i == 0 ? ACCENT : ACCENT_2);
                int angle = (int) ((tick / 5L + i * 120L) % 360L);
                g.drawArc(x - 7, y - 7, ring, ring, angle, 62);
            }
            g.setComposite(AlphaComposite.SrcOver);

            g.setColor(TEXT);
            g.setFont(new Font("Segoe UI", Font.BOLD, 30));
            g.drawString("MODWEFT", x + size + 18, y + 31);

            g.setColor(MUTED);
            g.setFont(new Font("Segoe UI", Font.PLAIN, 11));
            g.drawString("MULTI-LOADER RUNTIME  ·  MINECRAFT 26.3", x + size + 20, y + 51);

            String badge = progress >= 100 ? "READY" : "LOADING";
            g.setFont(new Font("Segoe UI", Font.BOLD, 11));
            FontMetrics fm = g.getFontMetrics();
            int bw = fm.stringWidth(badge) + 24;
            int bx = w - 42 - bw;
            int by = y + 10;
            g.setColor(progress >= 100 ? new Color(0x143A2B) : new Color(0x133044));
            g.fill(new RoundRectangle2D.Float(bx, by, bw, 24, 12, 12));
            g.setColor(progress >= 100 ? OK : ACCENT);
            g.drawString(badge, bx + 12, by + 16);

            g.setColor(LINE);
            g.drawLine(42, 128, w - 42, 128);
        }

        private void drawProgress(Graphics2D g, int w) {
            int x = 42;
            int y = 156;
            int barW = w - 84;
            int barH = 16;

            g.setColor(new Color(0x090D14));
            g.fill(new RoundRectangle2D.Float(x, y, barW, barH, barH, barH));

            int fillW = Math.max(0, Math.min(barW, barW * progress / 100));
            if (fillW > 0) {
                g.setPaint(new GradientPaint(x, y, ACCENT, x + barW, y, ACCENT_2));
                g.fill(new RoundRectangle2D.Float(x, y, fillW, barH, barH, barH));

                // 沿进度条移动的高光
                int phase = (int) ((System.currentTimeMillis() / 18) % (barW + 120)) - 120;
                if (phase < fillW) {
                    g.setComposite(AlphaComposite.SrcOver.derive(0.18f));
                    g.setColor(Color.WHITE);
                    g.fillRect(x + Math.max(0, phase), y, 70, barH);
                    g.setComposite(AlphaComposite.SrcOver);
                }
            }

            g.setColor(LINE);
            g.draw(new RoundRectangle2D.Float(x, y, barW, barH, barH, barH));

            g.setColor(TEXT);
            g.setFont(new Font("Segoe UI", Font.BOLD, 14));
            String pct = progress + "%";
            g.drawString(pct, w - 42 - g.getFontMetrics().stringWidth(pct), y - 8);

            g.setColor(MUTED);
            g.setFont(new Font("Segoe UI", Font.PLAIN, 10));
            g.drawString("BOOT SEQUENCE", x, y - 8);
        }

        private void drawDetails(Graphics2D g, int w) {
            g.setColor(TEXT);
            g.setFont(new Font("Segoe UI", Font.BOLD, 17));
            g.drawString(status, 42, 214);

            g.setColor(MUTED);
            g.setFont(new Font("Segoe UI", Font.PLAIN, 12));
            g.drawString(ellipsis(detail, w - 84, g), 42, 236);

            long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            long max = Runtime.getRuntime().maxMemory();
            int x = 42;
            int y = 258;
            int barW = w - 84;
            g.setColor(MUTED);
            g.setFont(new Font("Segoe UI", Font.PLAIN, 10));
            g.drawString("MEMORY", x, y);
            g.drawString(formatBytes(used) + " / " + formatBytes(max), x + 58, y);

            g.setColor(new Color(0x090D14));
            g.fill(new RoundRectangle2D.Float(x, y + 7, barW, 7, 7, 7));
            int memW = max <= 0 ? 0 : (int) Math.min(barW, barW * used / max);
            g.setPaint(new GradientPaint(x, y, OK, x + barW, y, ACCENT));
            g.fill(new RoundRectangle2D.Float(x, y + 7, memW, 7, 7, 7));
        }

        private void drawLog(Graphics2D g, int w, int h) {
            int x = 42;
            int y = 292;
            int boxW = w - 84;
            int boxH = h - y - 44;
            g.setColor(CARD);
            g.fill(new RoundRectangle2D.Float(x, y, boxW, boxH, 12, 12));
            g.setColor(LINE);
            g.draw(new RoundRectangle2D.Float(x, y, boxW, boxH, 12, 12));

            g.setColor(MUTED);
            g.setFont(new Font("Consolas", Font.BOLD, 10));
            g.drawString("LOADER LOG", x + 14, y + 20);

            List<String> lines;
            synchronized (LOGS) {
                lines = new ArrayList<>(LOGS);
            }
            g.setFont(new Font("Consolas", Font.PLAIN, 11));
            int lineY = y + 40;
            for (String line : lines) {
                g.setColor(ACCENT);
                g.drawString(">", x + 14, lineY);
                g.setColor(new Color(0xB8C6DB));
                g.drawString(ellipsis(line, boxW - 42, g), x + 28, lineY);
                lineY += 17;
            }
        }

        private void drawFooter(Graphics2D g, int w, int h) {
            g.setColor(MUTED);
            g.setFont(new Font("Segoe UI", Font.PLAIN, 10));
            g.drawString("FABRIC  ·  FORGE  ·  NEOFORGE   /   ONE PROCESS", 42, h - 18);
            String elapsed = ((System.currentTimeMillis() - STARTED_AT) / 1000) + "s";
            g.drawString(elapsed, w - 42 - g.getFontMetrics().stringWidth(elapsed), h - 18);
        }

        private static void drawCentered(Graphics2D g, String text, int x, int y, int w, int h) {
            FontMetrics fm = g.getFontMetrics();
            int tx = x + (w - fm.stringWidth(text)) / 2;
            int ty = y + (h - fm.getHeight()) / 2 + fm.getAscent();
            g.drawString(text, tx, ty);
        }

        private static String ellipsis(String text, int width, Graphics2D g) {
            if (text == null) {
                return "";
            }
            if (g.getFontMetrics().stringWidth(text) <= width) {
                return text;
            }
            String suffix = "...";
            int end = text.length();
            while (end > 0 && g.getFontMetrics().stringWidth(text.substring(0, end) + suffix) > width) {
                end--;
            }
            return text.substring(0, Math.max(0, end)) + suffix;
        }

        private static String formatBytes(long bytes) {
            if (bytes >= 1024L * 1024L * 1024L) {
                return String.format("%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0));
            }
            return (bytes / (1024L * 1024L)) + " MB";
        }
    }
}
