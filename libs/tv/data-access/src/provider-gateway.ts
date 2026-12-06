import type { UserData } from '@iptvnator/tv/util';
import { AndroidDeviceService, androidShellService } from './android-shell';
import {
    DeviceServiceLocator,
    DeviceServiceTransport,
    WebOsDeviceService,
} from './device-service';
import { DirectProviderTransport } from './direct-transport';
import type { ProviderGateway } from './gateway';
import { LoggedGateway } from './logged-gateway';
import { hasLunaBus } from './luna';
import { ProviderTransport } from './transport';

/**
 * - `server`: the home server the user configured; never replaced silently.
 * - `device`: the provider service built into this TV's app package.
 * - `direct`: the TV app requests providers itself (no Stalker).
 */
export type ProviderGatewayMode = 'server' | 'device' | 'direct';
type GatewaySettings = Pick<UserData, 'backend' | 'backendToken'>;

let webOs: WebOsDeviceService | undefined;
let android: AndroidDeviceService | undefined;

/**
 * The built-in provider service of this platform, if its package ships one:
 * the webOS JS service, or the Android TV shell's Java backend.
 */
export function deviceServiceLocator(): DeviceServiceLocator | undefined {
    if (hasLunaBus()) return (webOs ??= new WebOsDeviceService());
    if (androidShellService()) return (android ??= new AndroidDeviceService());
    return undefined;
}

export function providerGatewayMode(
    settings: GatewaySettings
): ProviderGatewayMode {
    if (settings.backend) return 'server';
    return deviceServiceLocator() ? 'device' : 'direct';
}

export function createProviderGateway(
    settings: GatewaySettings
): ProviderGateway {
    if (settings.backend)
        return new ProviderTransport(settings.backend, settings.backendToken);
    const locator = deviceServiceLocator();
    return locator
        ? new DeviceServiceTransport(locator)
        : new DirectProviderTransport();
}

/** {@link createProviderGateway} with every request recorded in the TV log. */
export function loggedProviderGateway(settings: GatewaySettings) {
    return new LoggedGateway(
        createProviderGateway(settings),
        providerGatewayMode(settings)
    );
}
