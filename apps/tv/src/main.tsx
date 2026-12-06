import { render } from 'preact';
import { startTvLog } from '@iptvnator/tv/data-access';
import { TvApp } from '@iptvnator/tv/feature';
import { currentTvPlatform, reportTvAppReady } from '@iptvnator/tv/ui';
import { tvPlatformLabels } from '@iptvnator/tv/util';
import './tokens.css';
import './theme.css';
import './horizontal-rail.css';
import './live-overlay.css';
import './programme-guide.css';
import './grid-guide.css';
import './detail-actions.css';
import './up-next.css';
const root = document.getElementById('app');
if (!root) throw new Error('Missing TV application root');
startTvLog({
    version: __TV_BUILD_INFO__.version,
    platform: tvPlatformLabels[currentTvPlatform()],
});
render(<TvApp buildInfo={__TV_BUILD_INFO__} />, root);
// The Android TV shell hides its splash once the first frame is drawn.
requestAnimationFrame(() => reportTvAppReady());

import './settings.css';
import './dialog.css';
import './about.css';
import './focus.css';
