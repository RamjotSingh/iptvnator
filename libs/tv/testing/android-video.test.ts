import { test, type TestContext } from 'node:test';
import assert from 'node:assert/strict';
import { JSDOM } from 'jsdom';
import { isAndroidVideo, NativePlayer } from '@iptvnator/tv/data-access';
import type { Media, Progress } from '@iptvnator/tv/util';

const item: Media = {
    id: 'movie',
    sourceId: 'source',
    providerId: '7',
    kind: 'movie',
    title: 'Synthetic film',
    raw: {},
};
const url = 'http://provider.example/movie/u/p/7.m3u8';
const ready = (session: number, change: Record<string, unknown> = {}) => ({
    session,
    state: 'ready',
    playWhenReady: true,
    playing: true,
    position: 0,
    duration: 600,
    live: false,
    seekable: [0, 600],
    seeking: false,
    seekId: 0,
    error: null,
    ...change,
});

function page(t: TestContext, shell = true) {
    const dom = new JSDOM('<video></video>', { pretendToBeVisual: true });
    const previous = {
        document: globalThis.document,
        window: globalThis.window,
    };
    const messages: unknown[][] = [];
    if (shell)
        Object.assign(dom.window, {
            __iptvnatorAndroid: {
                protocol: 1,
                url: 'http://127.0.0.1:43330/api',
                token: 'synthetic-token',
            },
            TvShell: {
                postMessage: (message: string) =>
                    messages.push(JSON.parse(message)),
            },
        });
    Object.assign(globalThis, {
        document: dom.window.document,
        window: dom.window,
    });
    t.after(() => {
        dom.window.close();
        Object.assign(globalThis, previous);
    });
    const video = dom.window.document.querySelector('video')!;
    let box = { left: 930, top: 152, width: 926, height: 523 };
    video.getBoundingClientRect = () => box as DOMRect;
    const native = (detail: Record<string, unknown>) =>
        dom.window.dispatchEvent(
            new dom.window.CustomEvent('iptvnator:android-media', { detail })
        );
    const frame = () =>
        new Promise((resolve) => dom.window.requestAnimationFrame(resolve));
    return {
        dom,
        video,
        messages,
        native,
        frame,
        place: (next: typeof box) => (box = next),
    };
}

test('in the Android shell NativePlayer drives the native player and follows its snapshots', async (t) => {
    const { dom, video, messages, native } = page(t);
    const saved: Progress[] = [];
    const failures: string[] = [];
    const confirmed: string[] = [];
    const player = new NativePlayer(
        video,
        async (progress) => void saved.push(progress),
        (message) => failures.push(message),
        () => undefined,
        undefined,
        (media) => confirmed.push(media.id)
    );
    assert.equal(isAndroidVideo(video), true);
    await player.play(item, { url }, 0);
    const load = messages.find((message) => message[1] === 'load')!;
    const session = (load[2] as { session: number }).session;
    assert.deepEqual(load, ['media', 'load', { session, url }]);
    assert.deepEqual(messages.at(-1), ['media', 'play', session]);
    assert.equal(video.querySelectorAll('source').length, 0);
    assert.equal(
        dom.window.Element.prototype.getAttribute.call(video, 'src'),
        null,
        'the WebView never loads the stream'
    );
    assert.deepEqual(
        messages.find((message) => message[1] === 'rect'),
        ['media', 'rect', 930, 152, 926, 523]
    );
    assert.equal(
        dom.window.document.documentElement.dataset.nativeVideo,
        'preview'
    );

    native(ready(session, { position: 3 }));
    native(ready(session - 1, { position: 99 }));
    assert.deepEqual(confirmed, ['movie']);
    assert.equal(player.hasConfirmedPlayback, true);
    assert.deepEqual(
        [video.readyState, video.duration, video.currentTime, video.paused],
        [4, 600, 3, false]
    );

    player.seekTo(42);
    assert.deepEqual(messages.at(-1), ['media', 'seek', session, 42, 1]);
    assert.equal(video.seeking, true);
    native(ready(session, { position: 3 }));
    assert.equal(
        video.seeking,
        true,
        'an older snapshot does not end the seek'
    );
    native(ready(session, { position: 42, seekId: 1 }));
    assert.equal(video.seeking, false);
    assert.equal(player.restoringPosition, false);

    native(
        ready(session, {
            position: 42,
            seekId: 1,
            playWhenReady: false,
            playing: false,
        })
    );
    assert.equal(video.paused, true, 'a pause by the shell reaches the page');
    assert.equal(saved.at(-1)?.seconds, 42);

    native(
        ready(session, {
            state: 'idle',
            playWhenReady: false,
            playing: false,
            error: { code: 2, name: 'ERROR_CODE_IO_BAD_HTTP_STATUS' },
        })
    );
    assert.equal(failures.length, 1);
    assert.deepEqual(
        { ...video.error },
        { code: 2, message: 'ERROR_CODE_IO_BAD_HTTP_STATUS' }
    );

    player.stop();
    assert.deepEqual(messages.slice(-2), [
        ['media', 'stop', session + 1],
        ['media', 'rect', 0, 0, 0, 0],
    ]);
    assert.equal(
        dom.window.document.documentElement.dataset.nativeVideo,
        undefined
    );
    native(ready(session, { position: 5 }));
    assert.equal(video.currentTime, 0, 'the stopped session is ignored');

    player.dispose();
    assert.equal(isAndroidVideo(video), false);
    assert.equal(Object.getOwnPropertyDescriptor(video, 'paused'), undefined);
});

test('the shell learns where the picture moves; fullscreen and an empty box are marked', async (t) => {
    const { dom, video, messages, frame, place } = page(t);
    const player = new NativePlayer(
        video,
        async () => undefined,
        () => undefined,
        () => undefined
    );
    await player.play(item, { url }, 0);
    place({
        left: 0,
        top: 0,
        width: dom.window.innerWidth,
        height: dom.window.innerHeight,
    });
    await frame();
    await frame();
    assert.deepEqual(messages.at(-1), [
        'media',
        'rect',
        0,
        0,
        dom.window.innerWidth,
        dom.window.innerHeight,
    ]);
    assert.equal(
        dom.window.document.documentElement.dataset.nativeVideo,
        'fullscreen'
    );
    place({ left: 0, top: 0, width: 0, height: 0 });
    await frame();
    await frame();
    assert.deepEqual(messages.at(-1), ['media', 'rect', 0, 0, 0, 0]);
    assert.equal(
        dom.window.document.documentElement.dataset.nativeVideo,
        undefined
    );
    player.dispose();
});

test('switching streams keeps one picture loop', async (t) => {
    const { video, frame } = page(t);
    let measured = 0;
    const measure = video.getBoundingClientRect;
    video.getBoundingClientRect = () => {
        measured++;
        return measure();
    };
    const player = new NativePlayer(
        video,
        async () => undefined,
        () => undefined,
        () => undefined
    );
    // Each play stops the previous stream and loads the next in the same task.
    for (let zap = 0; zap < 5; zap++) await player.play(item, { url }, 0);
    await frame();
    measured = 0;
    await frame();
    assert.equal(measured, 1, 'the picture is measured once a frame');
    player.dispose();
});

test('when the shell resumes by itself, as after retrying a stream as HLS, the page plays too', async (t) => {
    const { video, messages, native } = page(t);
    const confirmed: string[] = [];
    const player = new NativePlayer(
        video,
        async () => undefined,
        () => undefined,
        () => undefined,
        undefined,
        (media) => confirmed.push(media.id)
    );
    await player.play(item, { url: 'http://provider.example/live/u/p/7' }, 0);
    const events: string[] = [];
    for (const type of ['play', 'pause'])
        video.addEventListener(type, () => events.push(type));
    const load = messages.find((message) => message[1] === 'load')!;
    const session = (load[2] as { session: number }).session;
    const buffering = {
        state: 'buffering',
        playing: false,
        duration: -1,
        seekable: null,
    };
    native(ready(session, buffering));
    // The retry prepared the stream again before it resumed.
    native(ready(session, { ...buffering, playWhenReady: false }));
    native(ready(session, buffering));
    assert.equal(video.paused, false, 'the page follows the shell');
    assert.deepEqual(events, ['pause', 'play']);
    native(ready(session));
    assert.deepEqual(confirmed, ['movie']);
    assert.equal(player.hasConfirmedPlayback, true);
    player.dispose();
});

test('outside the Android shell the video element is left alone', (t) => {
    const { video, messages } = page(t, false);
    const player = new NativePlayer(
        video,
        async () => undefined,
        () => undefined,
        () => undefined
    );
    assert.equal(isAndroidVideo(video), false);
    assert.equal(Object.getOwnPropertyDescriptor(video, 'src'), undefined);
    assert.deepEqual(messages, []);
    // jsdom implements neither; a browser's own element answers both.
    Object.defineProperties(video, {
        pause: { value: () => undefined },
        load: { value: () => undefined },
    });
    player.dispose();
});
