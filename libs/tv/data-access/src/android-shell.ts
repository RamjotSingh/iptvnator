import type { DeviceService, DeviceServiceLocator } from './device-service';
import { ProviderUnavailableError } from './gateway';

/**
 * The Android TV shell (`tv-shell`): its native bridge, which accepts JSON
 * command arrays from the loopback page, and the backend description it
 * publishes before the app starts (`MainActivity.tvAppServiceScript`).
 */
interface AndroidShellScope {
    TvShell?: { postMessage?: (message: string) => void };
    __iptvnatorAndroid?: unknown;
}
const shellScope = () =>
    (typeof window === 'undefined' ? {} : window) as AndroidShellScope;

/** Only the shell's own server: its provider routes on loopback. */
const SHELL_API = /^http:\/\/127\.0\.0\.1:\d{1,5}\/api$/;

/** The shell's loopback backend, when this page runs in the Android TV shell. */
export function androidShellService(): DeviceService | undefined {
    const value = shellScope().__iptvnatorAndroid as
        { protocol?: unknown; url?: unknown; token?: unknown } | undefined;
    if (
        !value ||
        value.protocol !== 1 ||
        typeof value.url !== 'string' ||
        !SHELL_API.test(value.url) ||
        typeof value.token !== 'string' ||
        !value.token
    )
        return undefined;
    return { url: value.url, token: value.token };
}

export const hasAndroidShell = () => androidShellService() !== undefined;

/** Sends a command to the shell; false where there is no Android shell. */
export function androidShellCommand(name: string, ...args: unknown[]) {
    const bridge = shellScope().TvShell;
    if (!hasAndroidShell() || typeof bridge?.postMessage !== 'function')
        return false;
    bridge.postMessage(JSON.stringify([name, ...args]));
    return true;
}

export const ANDROID_SERVICE_UNAVAILABLE =
    'IPTVnator’s service on this TV is not available. Restart the app, or add a home server in Settings.';

/**
 * The Android shell's embedded Java backend. It runs while the app is open;
 * when the shell restarts it, the page reloads with the new description, so
 * there is nothing to start or forget here.
 */
export class AndroidDeviceService implements DeviceServiceLocator {
    locate(signal: AbortSignal): Promise<DeviceService> {
        if (signal.aborted)
            return Promise.reject(new DOMException('Aborted', 'AbortError'));
        const service = androidShellService();
        return service
            ? Promise.resolve(service)
            : Promise.reject(
                  new ProviderUnavailableError(ANDROID_SERVICE_UNAVAILABLE)
              );
    }
    invalidate() {
        // The shell owns the server; see the class comment.
    }
}
