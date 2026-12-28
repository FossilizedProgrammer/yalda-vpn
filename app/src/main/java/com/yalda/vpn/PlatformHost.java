package com.yalda.vpn;

public interface PlatformHost {
    boolean protect(int fd);

    int resolveUid(int protocol, String source, String target);

    String resolvePackage(int uid);
}
