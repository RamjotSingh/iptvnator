package org.tvshell.iptvnator.backend;

import java.io.IOException;

/** A web app bundled in the APK that the loopback server serves next to the {@code /api} routes. */
public interface StaticSite {

    ShellSite.Resource serve(String path) throws IOException;

    /** The layout viewport width in CSS px, or {@link ShellSite#DEVICE_VIEWPORT}. */
    void setLayoutWidth(int layoutWidth);

    /** The screen width in CSS px at scale 1 (Android dp), so the page scale can be pinned; 0 when unknown. */
    void setScreenWidth(int screenWidth);
}
