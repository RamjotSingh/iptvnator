/** Run against a debug APK on an Android TV emulator, where the shell serves the TV app.
 * Clears the app's data. Requires ffmpeg with libx264.
 * ANDROID_HOME=/path/to/sdk node tv-shell/tests/android-tv-app.mjs emulator-5554
 * TVSHELL_TEST_MOVIES sets the synthetic movie list's length (default 200000, about 70 MB:
 * more than the shell could hold whole, so only a relayed list loads).
 * Covers the token gateway, relayed lists, playlist conversion, Media3 playback (HLS, also behind
 * an address without .m3u8, MPEG-TS, a stream that ends, a refused address), keys, Diagnostics
 * and exit.
 */
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { existsSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { basename, join } from 'node:path';
import { setTimeout as delay } from 'node:timers/promises';
import { gzipSync } from 'node:zlib';
import { _android, expect } from '@playwright/test';

const serial = process.argv[2];
assert.ok(serial?.startsWith('emulator-') && process.env.ANDROID_HOME, 'Set ANDROID_HOME and pass an emulator serial.');
const app = 'org.tvshell.iptvnator';
const adb = (...args) => execFileSync(join(process.env.ANDROID_HOME, 'platform-tools/adb'), ['-s', serial, ...args],
    { encoding: 'utf8', timeout: 20000 });
const key = (code) => adb('shell', 'input', 'keyevent', code);
const topActivity = () => adb('shell', 'dumpsys', 'activity', 'activities')
    .split('\n').find((line) => line.includes('topResumedActivity')) || '';
assert.match(adb('shell', 'pm', 'list', 'features'), /feature:android\.software\.leanback\b/,
    'Use an Android TV emulator: other devices get the PWA.');

const user = 'synthetic-user';
const pass = 'synthetic-pass';
const movies = Number(process.env.TVSHELL_TEST_MOVIES ?? 200000);
const fixtures = mkdtempSync(join(tmpdir(), 'iptvnator-tv-app-test-'));
const servers = [];
let device;
try {
    // Two minutes of synthetic H.264/AAC: as HLS for the Xtream channel, as one MPEG-TS file for the playlist.
    const mp4 = join(fixtures, 'synthetic.mp4');
    execFileSync('ffmpeg', ['-nostdin', '-loglevel', 'error',
        '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=25',
        '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=48000',
        '-t', '120', '-c:v', 'libx264', '-preset', 'ultrafast', '-g', '25', '-pix_fmt', 'yuv420p',
        '-c:a', 'aac', mp4]);
    execFileSync('ffmpeg', ['-nostdin', '-loglevel', 'error', '-i', mp4, '-c', 'copy',
        '-hls_time', '2', '-hls_list_size', '0', '-hls_segment_filename', join(fixtures, 'segment%d.ts'),
        join(fixtures, 'synthetic.m3u8')]);
    execFileSync('ffmpeg', ['-nostdin', '-loglevel', 'error', '-i', mp4, '-c', 'copy', '-f', 'mpegts',
        join(fixtures, 'synthetic.ts')]);
    // A channel whose stream ends after four seconds.
    execFileSync('ffmpeg', ['-nostdin', '-loglevel', 'error', '-i', mp4, '-t', '4', '-c', 'copy', '-f', 'mpegts',
        join(fixtures, 'short.ts')]);

    const movieList = gzipSync(Buffer.from(JSON.stringify(Array.from({ length: movies }, (_, i) => ({
        num: i + 1,
        name: `Synthetic Movie ${String(i).padStart(6, '0')}`,
        stream_type: 'movie',
        stream_id: 500000 + i,
        stream_icon: `http://images.example/posters/${i}.jpg`,
        rating: String((i % 90) / 10),
        rating_5based: (i % 90) / 20,
        added: String(1700000000 + i),
        is_adult: '0',
        category_id: '2',
        container_extension: 'mp4',
        custom_sid: '',
        direct_source: '',
        plot: 'A synthetic film used only to measure how the TV handles a long list.',
    })))));
    const json = (res, value) => {
        const body = Buffer.from(JSON.stringify(value));
        res.writeHead(200, { 'Content-Type': 'application/json', 'Content-Length': body.length });
        res.end(body);
    };
    const file = (req, res, path, type) => {
        const data = readFileSync(path);
        const range = /^bytes=(\d+)-(\d*)$/.exec(req.headers.range ?? '');
        const start = range ? Number(range[1]) : 0;
        const end = range?.[2] ? Math.min(Number(range[2]), data.length - 1) : data.length - 1;
        res.writeHead(range ? 206 : 200, {
            'Content-Type': type,
            'Content-Length': end - start + 1,
            'Accept-Ranges': 'bytes',
            ...(range ? { 'Content-Range': `bytes ${start}-${end}/${data.length}` } : {}),
        });
        res.end(data.subarray(start, end + 1));
    };
    const provider = createServer((req, res) => {
        const url = new URL(req.url, 'http://127.0.0.1');
        const name = basename(url.pathname);
        if (url.pathname === '/player_api.php') {
            if (url.searchParams.get('username') !== user || url.searchParams.get('password') !== pass)
                return json(res, { user_info: { auth: 0, status: 'Disabled' } });
            const action = url.searchParams.get('action') ?? '';
            if (action === 'get_vod_streams') {
                res.writeHead(200, { 'Content-Type': 'application/json', 'Content-Encoding': 'gzip', 'Content-Length': movieList.length });
                return res.end(movieList);
            }
            const now = Math.floor(Date.now() / 1000);
            const answers = {
                '': {
                    user_info: { username: user, password: pass, auth: 1, status: 'Active', exp_date: String(now + 86400 * 365),
                        is_trial: '0', active_cons: '0', max_connections: '1', allowed_output_formats: ['m3u8', 'ts'] },
                    server_info: { url: '127.0.0.1', port: String(provider.address().port), server_protocol: 'http', timezone: 'UTC',
                        timestamp_now: now },
                },
                get_live_categories: [{ category_id: '1', category_name: 'Synthetic Live', parent_id: 0 }],
                get_live_streams: [{ num: 1, name: 'Synthetic HLS Channel', stream_type: 'live', stream_id: 101, stream_icon: '',
                    epg_channel_id: '', added: '1700000000', category_id: '1', custom_sid: '', tv_archive: 0, direct_source: '',
                    tv_archive_duration: 0 }],
                get_vod_categories: [{ category_id: '2', category_name: 'Synthetic Movies', parent_id: 0 }],
                get_series_categories: [{ category_id: '3', category_name: 'Synthetic Series', parent_id: 0 }],
                get_series: [{ num: 1, name: 'Synthetic Series 1', series_id: 301, cover: '', plot: '', cast: '', director: '',
                    genre: '', releaseDate: '2020-01-01', last_modified: '1700000000', rating: '7', rating_5based: 3.5,
                    backdrop_path: [], youtube_trailer: '', episode_run_time: '30', category_id: '3' }],
                get_short_epg: { epg_listings: [] },
            };
            answers.get_account_info = answers[''];
            return json(res, answers[action] ?? []);
        }
        if (url.pathname === '/synthetic.m3u') {
            const base = `http://127.0.0.1:${provider.address().port}`;
            res.writeHead(200, { 'Content-Type': 'audio/x-mpegurl' });
            return res.end([
                '#EXTM3U',
                '#EXTINF:-1 tvg-id="synthetic-ts" group-title="Synthetic",Synthetic TS Channel',
                `${base}/media/synthetic.ts`,
                '#EXTINF:-1 group-title="Synthetic",Synthetic HLS Without Extension',
                `${base}/media/hls-stream`,
                '#EXTINF:-1 group-title="Synthetic",Synthetic Short Channel',
                `${base}/media/short.ts`,
                '#EXTINF:-1 group-title="Synthetic",Synthetic RTSP Channel',
                'rtsp://stream.example/synthetic',
                '',
            ].join('\n'));
        }
        // An HLS manifest behind an address without .m3u8, as some portals serve them.
        if ((url.pathname.startsWith('/live/') && name.endsWith('.m3u8')) || url.pathname === '/media/hls-stream')
            return file(req, res, join(fixtures, 'synthetic.m3u8'), 'application/vnd.apple.mpegurl');
        if (name.endsWith('.ts') && existsSync(join(fixtures, name))) return file(req, res, join(fixtures, name), 'video/mp2t');
        res.writeHead(404).end();
    });
    await new Promise((resolve) => provider.listen(0, '127.0.0.1', resolve));
    servers.push(provider);
    const port = provider.address().port;
    adb('reverse', `tcp:${port}`, `tcp:${port}`);
    const origin = `http://127.0.0.1:${port}`;

    adb('shell', 'pm', 'clear', app);
    adb('shell', 'am', 'start', '-n', `${app}/.ui.MainActivity`);
    device = (await _android.devices({ omitDriverInstall: true })).find((value) => value.serial() === serial);
    assert.ok(device, 'Emulator was not found.');
    const page = await (await device.webView({ pkg: app })).page();
    await page.waitForFunction(() => !!document.querySelector('#app')?.children.length, null, { timeout: 60000 });

    // The TV app on its 1920 px canvas, not the PWA.
    assert.equal(await page.locator('app-root').count(), 0, 'The PWA must not be served on a TV.');
    assert.equal(await page.evaluate(() => window.innerWidth), 1920);
    await page.evaluate(() => {
        window.__media = [];
        window.addEventListener('iptvnator:android-media', (event) => window.__media.push(event.detail));
    });

    // Only this start's token opens the shell's provider gateway.
    const service = await page.evaluate(() => window.__iptvnatorAndroid);
    assert.equal(service.protocol, 1);
    assert.match(service.url, /^http:\/\/127\.0\.0\.1:\d+\/api$/);
    assert.deepEqual(await page.evaluate(async ({ url, token }) => {
        const refused = await fetch(`${url}/health`);
        const wrong = await fetch(`${url}/health`, { headers: { Authorization: 'Bearer synthetic-wrong-token' } });
        const accepted = await fetch(`${url}/health`, { headers: { Authorization: `Bearer ${token}` } });
        return [refused.status, (await refused.json()).code, wrong.status, accepted.status, (await accepted.json()).status];
    }, service), [401, 'GATEWAY_TOKEN_REJECTED', 401, 200, 'ok']);
    const serviceLog = () => page.evaluate(async ({ url, token }) => {
        const response = await fetch(`${url}/log`, { headers: { Authorization: `Bearer ${token}` } });
        return (await response.json()).entries.map((entry) => entry.text).join('\n');
    }, service);

    const nav = (label) => page.getByRole('navigation').getByRole('button', { name: label, exact: true }).click();
    const fill = async (locator, value) => {
        await locator.click();
        await locator.fill(value);
    };
    async function addSource(type, name, url) {
        await nav('Sources');
        await page.getByRole('button', { name: type, exact: true }).click();
        await fill(page.getByLabel('IPTVnator backend URL'), '');
        await fill(page.getByLabel('Name', { exact: true }), name);
        await fill(page.getByLabel(type === 'M3U' ? 'Playlist URL' : 'Provider URL'), url);
        if (type === 'XTREAM') {
            await fill(page.getByLabel(/^Username/), user);
            await fill(page.getByLabel('Password', { exact: true }), pass);
        }
        await page.getByRole('button', { name: 'Save and connect' }).click();
        await expect(page.locator('.source-form')).toHaveCount(0, { timeout: 60000 });
        await expect(page.locator('.loading')).toBeHidden({ timeout: 120000 });
        await expect(page.locator('.error')).toHaveCount(0);
    }
    const nativeVideo = () => page.evaluate(() => document.documentElement.dataset.nativeVideo ?? '');
    // Native player reports only count from `from` on, and only for a session newer than `session`.
    const mark = () => page.evaluate(() => window.__media.length);
    const lastSession = () => page.evaluate(() => window.__media.at(-1)?.session ?? 0);
    const reported = (from, playing, session = 0) => expect.poll(() => page.evaluate((expected) =>
        window.__media.slice(expected.from).some((snapshot) => snapshot.session > expected.session
            && snapshot.state === 'ready' && snapshot.playing === expected.playing), { from, playing, session }),
    { timeout: 30000 }).toBe(true);
    const paused = () => page.evaluate(() => document.querySelector('video').paused);

    await addSource('XTREAM', 'Synthetic Xtream', origin);

    // A list the shell could not hold whole is relayed as it arrives.
    await nav('Movies');
    await expect(page.locator('.poster-card strong').first()).toBeVisible({ timeout: 180000 });
    await expect(page.locator('.error')).toHaveCount(0);
    assert.match(await serviceLog(), /xtream get_vod_streams: relayed \d+\.\d MB/);

    // Live HLS plays in Media3 behind the WebView, in the preview box and fullscreen.
    await nav('TV');
    await page.locator('[data-focus="live-category:"]').click();
    const hls = page.locator('.channel', { hasText: 'Synthetic HLS Channel' });
    let from = await mark();
    await hls.click();
    await expect(page.locator('.native-player.preview')).toBeVisible();
    await reported(from, true);
    await expect.poll(nativeVideo).toBe('preview');
    await hls.click();
    await expect(page.locator('.native-player.fullscreen')).toBeVisible();
    await expect.poll(nativeVideo).toBe('fullscreen');

    // Remote media keys and Back reach the app through the shell.
    from = await mark();
    key('KEYCODE_MEDIA_PAUSE');
    await reported(from, false);
    await expect.poll(paused).toBe(true);
    from = await mark();
    key('KEYCODE_MEDIA_PLAY');
    await reported(from, true);
    await expect.poll(paused).toBe(false);
    key('KEYCODE_BACK');
    await expect(page.locator('.native-player.preview')).toBeVisible();
    await expect.poll(nativeVideo).toBe('preview');

    // A playlist is converted while it arrives, and its MPEG-TS channel plays.
    await addSource('M3U', 'Synthetic Playlist', `${origin}/synthetic.m3u`);
    assert.match(await serviceLog(), /parse playlist: converted 4 entries into/);
    await nav('TV');
    await page.locator('[data-focus="live-category:"]').click();
    const channel = (name) => page.locator('.channel', { hasText: name });
    let previous = await lastSession();
    from = await mark();
    await channel('Synthetic TS Channel').click();
    await expect(page.locator('.native-player.preview')).toBeVisible();
    await reported(from, true, previous);
    assert.match(await page.evaluate(() => document.querySelector('video').src), /\/media\/synthetic\.ts$/);

    // HLS behind an address without .m3u8 is retried as HLS, and the page knows it plays.
    previous = await lastSession();
    from = await mark();
    await channel('Synthetic HLS Without Extension').click();
    await reported(from, true, previous);
    await expect.poll(paused).toBe(false);

    // A stream that ends pauses, as a browser's video element does, and Play starts it again.
    previous = await lastSession();
    from = await mark();
    await channel('Synthetic Short Channel').click();
    await reported(from, true, previous);
    await expect.poll(() => page.evaluate(() => {
        const last = window.__media.at(-1);
        const video = document.querySelector('video');
        return last.state === 'ended' && !last.playWhenReady && video.paused && video.ended;
    }), { timeout: 30000 }).toBe(true);
    from = await mark();
    key('KEYCODE_MEDIA_PLAY');
    await reported(from, true);
    await expect.poll(paused).toBe(false);

    // An address the player cannot open is reported instead of waited for.
    from = await mark();
    await channel('Synthetic RTSP Channel').click();
    await expect.poll(() => page.evaluate((start) => window.__media.slice(start)
        .some((snapshot) => snapshot.error?.name === 'UNSUPPORTED_ADDRESS'), from)).toBe(true);
    await expect(page.getByText('This stream could not be played', { exact: false })).toBeVisible();

    // Diagnostics reads the shell's own log.
    await nav('Settings');
    await page.getByRole('tab', { name: /^Diagnostics/ }).click();
    await expect(page.locator('.diagnostics-facts')).toContainText('This TV’s service');
    const relayed = page.locator('.log-entry', { hasText: 'get_vod_streams: relayed' }).first();
    await expect(relayed.locator('.log-area')).toHaveText('service');

    // Back returns Home, and Back on Home leaves the app.
    key('KEYCODE_BACK');
    await expect(page.getByRole('navigation').getByRole('button', { name: 'Home', exact: true }))
        .toHaveAttribute('aria-current', 'page');
    key('KEYCODE_BACK');
    for (let attempt = 0; attempt < 25 && topActivity().includes(app); attempt++) await delay(200);
    assert.ok(!topActivity().includes(app), 'Back on Home must leave the app.');
    console.log('PASS the TV app runs in the shell: gateway, relayed lists, playlists, playback, keys, diagnostics and exit');
} finally {
    await device?.close();
    for (const server of servers) {
        try {
            adb('reverse', '--remove', `tcp:${server.address().port}`);
        } catch {
            // the emulator may be gone
        }
        server.close();
    }
    rmSync(fixtures, { recursive: true, force: true });
}
