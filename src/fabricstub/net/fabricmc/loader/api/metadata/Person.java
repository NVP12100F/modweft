package net.fabricmc.loader.api.metadata;

/** 桩：ModMenu 展示作者/贡献者时需要的最小 Person 形状。 */
public interface Person {
    String getName();

    default ContactInformation getContact() {
        return ContactInformation.EMPTY;
    }
}
