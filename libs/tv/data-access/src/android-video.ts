import { androidShellCommand, hasAndroidShell } from './android-shell';

/** A snapshot of the shell's Media3 player (`EmbeddedPlayer.java`), in seconds. */
interface NativeMedia {
    session: number;
    state: 'idle' | 'buffering' | 'ready' | 'ended';
    playWhenReady: boolean;
    playing: boolean;
    position: number;
    /** Negative while unknown. */
    duration: number;
    live: boolean;
    seekable: [number, number] | null;
    seeking: boolean;
    /** The last seek the player received, so an older snapshot cannot end a newer seek. */
    seekId: number;
    error: { code: number; name: string } | null;
}
const EVENT = 'iptvnator:android-media';
const idle = (session: number): NativeMedia => ({
    session,
    state: 'idle',
    playWhenReady: false,
    playing: false,
    position: 0,
    duration: -1,
    live: false,
    seekable: null,
    seeking: false,
    seekId: 0,
    error: null,
});
const proxies = new WeakSet<HTMLVideoElement>();

/** True for a video element whose playback the Android shell's native player owns. */
export const isAndroidVideo = (video: HTMLVideoElement) => proxies.has(video);

/**
 * In the Android TV shell, the app's one `<video>` becomes a stand-in for the
 * shell's Media3 player, which draws on a surface behind the transparent page:
 * the element never loads media itself. Its media properties and methods
 * drive the native player, native state arrives as the standard media events,
 * and the element's box tells the shell where to draw. While video shows, the
 * root element carries `data-native-video` (`preview` or `fullscreen`) so the
 * page leaves that area transparent. Elsewhere this does nothing.
 */
export function installAndroidVideo(video: HTMLVideoElement): () => void {
    if (!hasAndroidShell() || proxies.has(video)) return () => undefined;
    proxies.add(video);
    const root = video.ownerDocument.documentElement;
    let src = '';
    let currentSrc = '';
    let session = Date.now();
    let media = idle(session);
    let paused = true;
    let metadata = false;
    let ready = false;
    let seekTarget: number | undefined;
    let seekId = 0;
    let frame = 0;
    /** The box last sent to the shell; the picture starts hidden. */
    let rect = '0,0,0,0';
    // Events from the element's own window: another realm's Event is rejected.
    const MediaEvent = video.ownerDocument.defaultView?.Event ?? Event;
    const fire = (type: string) => video.dispatchEvent(new MediaEvent(type));
    const send = (...args: unknown[]) => androidShellCommand('media', ...args);
    const view = video.ownerDocument.defaultView;

    const place = () => {
        // A direct call replaces the queued one, so at most one loop runs.
        if (frame) view?.cancelAnimationFrame(frame);
        frame = 0;
        const box = currentSrc ? video.getBoundingClientRect() : undefined;
        const shown = !!box && box.width > 0 && box.height > 0;
        const next = shown
            ? [box.left, box.top, box.width, box.height].map(Math.round)
            : [0, 0, 0, 0];
        if (next.join() !== rect) {
            rect = next.join();
            send('rect', ...next);
        }
        if (!shown) delete root.dataset.nativeVideo;
        else
            root.dataset.nativeVideo =
                view && box.width >= view.innerWidth - 1
                    ? 'fullscreen'
                    : 'preview';
        if (currentSrc && view) frame = view.requestAnimationFrame(place);
    };
    const apply = (next: NativeMedia) => {
        const previous = media;
        media = next;
        if (!metadata && (next.state === 'ready' || next.duration >= 0)) {
            metadata = true;
            fire('loadedmetadata');
            fire('durationchange');
        } else if (
            metadata &&
            (previous.duration !== next.duration || previous.live !== next.live)
        )
            fire('durationchange');
        if (!ready && next.state === 'ready') {
            ready = true;
            fire('loadeddata');
            fire('canplay');
        }
        if (
            seekTarget !== undefined &&
            next.seekId === seekId &&
            !next.seeking &&
            next.state !== 'buffering'
        ) {
            seekTarget = undefined;
            fire('seeked');
        }
        // The shell resumed by itself, for example after retrying a stream as HLS.
        if (!previous.playWhenReady && next.playWhenReady && paused) {
            paused = false;
            fire('play');
        }
        if (next.playing && !previous.playing) fire('playing');
        // The shell paused by itself, for example when the app left the screen.
        if (previous.playWhenReady && !next.playWhenReady && !paused) {
            paused = true;
            fire('pause');
        }
        if (
            ready &&
            next.state === 'buffering' &&
            next.playWhenReady &&
            previous.state !== 'buffering'
        )
            fire('waiting');
        if (next.position !== previous.position) {
            fire('timeupdate');
            fire('progress');
        }
        if (next.state === 'ended' && previous.state !== 'ended') {
            if (!paused) {
                paused = true;
                fire('pause');
            }
            fire('ended');
        }
        if (next.error && !previous.error) fire('error');
    };
    const receive = (event: Event) => {
        const next = (event as CustomEvent<NativeMedia>).detail;
        if (next && next.session === session) apply(next);
    };
    const load = () => {
        const had = !!currentSrc;
        session += 1;
        media = idle(session);
        paused = true;
        metadata = ready = false;
        seekTarget = undefined;
        seekId = 0;
        currentSrc = src;
        if (src) {
            send('load', { session, url: src });
            if (!frame) place();
        } else {
            send('stop', session);
            place();
            if (had) fire('emptied');
        }
    };

    view?.addEventListener(EVENT, receive);
    const original = {
        getAttribute: video.getAttribute,
        removeAttribute: video.removeAttribute,
    };
    Object.defineProperties(video, {
        src: {
            configurable: true,
            get: () => src,
            set: (value: string) => {
                src = String(value);
            },
        },
        currentSrc: { configurable: true, get: () => currentSrc },
        readyState: {
            configurable: true,
            get: () =>
                media.state === 'ready' || media.state === 'ended'
                    ? 4
                    : ready
                      ? 2
                      : metadata
                        ? 1
                        : 0,
        },
        paused: { configurable: true, get: () => paused },
        ended: { configurable: true, get: () => media.state === 'ended' },
        seeking: { configurable: true, get: () => seekTarget !== undefined },
        currentTime: {
            configurable: true,
            get: () => seekTarget ?? media.position,
            set: (value: number) => {
                if (!currentSrc || !Number.isFinite(value)) return;
                seekTarget = Math.max(0, value);
                seekId += 1;
                send('seek', session, seekTarget, seekId);
                fire('seeking');
            },
        },
        duration: {
            configurable: true,
            get: () =>
                !metadata
                    ? NaN
                    : media.live
                      ? Infinity
                      : media.duration >= 0
                        ? media.duration
                        : NaN,
        },
        seekable: {
            configurable: true,
            get: () => {
                const range = media.seekable;
                const at = (value: number) => (index: number) => {
                    if (!range || index !== 0) throw new RangeError('index');
                    return value;
                };
                return {
                    length: range ? 1 : 0,
                    start: at(range?.[0] ?? 0),
                    end: at(range?.[1] ?? 0),
                };
            },
        },
        error: {
            configurable: true,
            get: () =>
                media.error
                    ? { code: media.error.code, message: media.error.name }
                    : null,
        },
        play: {
            configurable: true,
            value: () => {
                if (!currentSrc && src) load();
                if (paused) {
                    paused = false;
                    fire('play');
                }
                send('play', session);
                return Promise.resolve();
            },
        },
        pause: {
            configurable: true,
            value: () => {
                if (!paused) {
                    paused = true;
                    fire('pause');
                }
                send('pause', session);
            },
        },
        load: { configurable: true, value: load },
        getAttribute: {
            configurable: true,
            value: (name: string) =>
                name === 'src'
                    ? src || null
                    : original.getAttribute.call(video, name),
        },
        removeAttribute: {
            configurable: true,
            value: (name: string) =>
                name === 'src'
                    ? (src = '')
                    : original.removeAttribute.call(video, name),
        },
    });
    return () => {
        src = '';
        if (currentSrc) load();
        if (frame) view?.cancelAnimationFrame(frame);
        frame = 0;
        view?.removeEventListener(EVENT, receive);
        delete root.dataset.nativeVideo;
        for (const name of [
            'src',
            'currentSrc',
            'readyState',
            'paused',
            'ended',
            'seeking',
            'currentTime',
            'duration',
            'seekable',
            'error',
            'play',
            'pause',
            'load',
            'getAttribute',
            'removeAttribute',
        ])
            delete (video as unknown as Record<string, unknown>)[name];
        proxies.delete(video);
    };
}
