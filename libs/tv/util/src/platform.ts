export type TvPlatform = 'webos' | 'tizen' | 'android' | 'browser';

/** `androidShell`: the page runs in the Android TV shell, which publishes its backend. */
export function detectTvPlatform(
    userAgent: string,
    hasTizen: boolean,
    androidShell = false
): TvPlatform {
    if (hasTizen || /\bTizen\b/i.test(userAgent)) return 'tizen';
    if (/web0s|webos|netcast/i.test(userAgent)) return 'webos';
    if (androidShell) return 'android';
    return 'browser';
}

export const tvPlatformLabels: Record<TvPlatform, string> = {
    webos: 'webOS TV',
    tizen: 'Samsung Tizen TV',
    android: 'Android TV',
    browser: 'Web browser',
};

export const tvBackCodes = { webos: 461, tizen: 10009 } as const;

/** Editing controls decide locally whether Backspace belongs to text entry. */
export function isBackKey(event: { key: string; keyCode: number }): boolean {
    return (
        event.keyCode === tvBackCodes.webos ||
        event.keyCode === tvBackCodes.tizen ||
        ['Escape', 'BrowserBack', 'Backspace'].includes(event.key)
    );
}

export const tvMediaKeys = [
    { name: 'MediaPlay', code: 415, action: 'play' },
    { name: 'MediaPause', code: 19, action: 'pause' },
    { name: 'MediaStop', code: 413, action: 'stop' },
    { name: 'MediaRewind', code: 412, action: 'rewind' },
    { name: 'MediaFastForward', code: 417, action: 'forward' },
    { name: 'MediaPlayPause', code: 10252, action: 'toggle' },
] as const;
export type TvMediaAction = (typeof tvMediaKeys)[number]['action'];
/**
 * webOS and Tizen report media keys by code; the Android TV shell sends the
 * standard key names, which are also the names Tizen registers.
 */
export const mediaKeyAction = (
    code: number,
    key?: string
): TvMediaAction | undefined =>
    tvMediaKeys.find((media) => media.code === code || media.name === key)
        ?.action;
