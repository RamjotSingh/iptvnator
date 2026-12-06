import { test } from 'node:test';
import assert from 'node:assert/strict';
import {
    ANDROID_SERVICE_UNAVAILABLE,
    AndroidDeviceService,
    createProviderGateway,
    DeviceServiceTransport,
    providerGatewayMode,
    ProviderUnavailableError,
} from '@iptvnator/tv/data-access';
import type { Source } from '@iptvnator/tv/util';

const xtream: Source = {
    id: 'x',
    provider: 'xtream',
    name: 'Synthetic Xtream',
    url: 'http://provider.example/base/',
    username: 'u',
    password: 'p',
};
const signal = () => new AbortController().signal;
const none = { backend: '', backendToken: '' };
const shell = {
    protocol: 1,
    url: 'http://127.0.0.1:43330/api',
    token: 'shell-token',
};

function shellWindow(t: { after(fn: () => void): void }, value: object) {
    const scope = globalThis as { window?: unknown };
    scope.window = value;
    t.after(() => delete scope.window);
    return scope;
}

test('the Android TV shell backend serves the device gateway with the token it published', async (t) => {
    shellWindow(t, { __iptvnatorAndroid: shell });
    assert.equal(providerGatewayMode(none), 'device');
    const requests: { url: string; auth?: string }[] = [];
    t.mock.method(
        globalThis,
        'fetch',
        async (url: string, init?: RequestInit) => {
            requests.push({
                url,
                auth: (init?.headers as Record<string, string>)?.Authorization,
            });
            return Response.json(
                url.endsWith('/provider-targets')
                    ? { targetId: 'target' }
                    : { payload: { ok: true } }
            );
        }
    );
    const gateway = createProviderGateway(none);
    assert(gateway instanceof DeviceServiceTransport);
    assert.deepEqual(await gateway.request(xtream, 'xtream', {}, signal()), {
        ok: true,
    });
    assert.deepEqual(
        requests.map((request) => request.url.split('?')[0]),
        [
            'http://127.0.0.1:43330/api/provider-targets',
            'http://127.0.0.1:43330/api/xtream',
        ]
    );
    assert(requests.every((request) => request.auth === 'Bearer shell-token'));
});

test('only the shell loopback backend is used; without it the TV requests providers directly', async (t) => {
    const scope = shellWindow(t, {});
    for (const description of [
        { ...shell, url: 'http://192.0.2.10:43330/api' },
        { ...shell, url: 'http://127.0.0.1:43330/' },
        { ...shell, protocol: 2 },
        { ...shell, token: '' },
    ]) {
        scope.window = { __iptvnatorAndroid: description };
        assert.equal(providerGatewayMode(none), 'direct');
    }
    scope.window = {};
    await assert.rejects(
        new AndroidDeviceService().locate(signal()),
        (error: unknown) =>
            error instanceof ProviderUnavailableError &&
            error.message === ANDROID_SERVICE_UNAVAILABLE
    );
});
