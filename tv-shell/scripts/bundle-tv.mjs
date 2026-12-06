#!/usr/bin/env node
// Copies a built IPTVnator TV app (dist/apps/tv of `pnpm nx build tv`) into the Android
// project's assets: Android TV and Fire TV serve it instead of the PWA (see TvAppSite).
//   node tv-shell/scripts/bundle-tv.mjs dist/apps/tv
import {
    cpSync,
    existsSync,
    mkdirSync,
    readdirSync,
    rmSync,
    statSync,
} from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const source = process.argv[2];
if (!source) {
    console.error('usage: bundle-tv.mjs <dist/apps/tv>');
    process.exit(1);
}
const from = resolve(source);
if (!existsSync(join(from, 'index.html'))) {
    console.error(
        `no index.html in ${from}: build the TV app first (pnpm nx build tv)`
    );
    process.exit(1);
}
const dest = resolve(
    dirname(fileURLToPath(import.meta.url)),
    '../android/app/src/main/assets/tv'
);
mkdirSync(dest, { recursive: true });
// Purge the previous bundle but keep the tracked placeholder; AAPT ignores dotfiles,
// so .gitkeep never ships in the APK.
for (const name of readdirSync(dest)) {
    if (name !== '.gitkeep') rmSync(join(dest, name), { recursive: true });
}
// The webOS package description and launcher icons belong to the LG package only.
const webOsOnly = new Set(['appinfo.json', 'icon.png', 'large-icon.png']);
cpSync(from, dest, {
    recursive: true,
    filter: (path) => !webOsOnly.has(relative(from, path)),
});

let files = 0;
let bytes = 0;
const count = (dir) => {
    for (const name of readdirSync(dir)) {
        if (name === '.gitkeep') continue;
        const path = join(dir, name);
        const stat = statSync(path);
        if (stat.isDirectory()) count(path);
        else {
            files += 1;
            bytes += stat.size;
        }
    }
};
count(dest);
console.log(
    `TV app bundled into ${dest} (${(bytes / 1024).toFixed(0)} KiB, ${files} files)`
);
