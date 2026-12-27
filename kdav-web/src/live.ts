/* Keeps the list up to date while others change the folder. The server only says when to load it again. */

import { refreshAfterChange } from './list';
import { isInProgress } from './status';
import { hasStatus, pathOf, send, urlOf } from './webdav';

const PATH = `${pathOf([])}?action=watch`;

/** How long to wait after a refusal, in milliseconds. Browsers do not wait much longer after a lost connection. */
const PAUSE = 3000;

let changes: EventSource | null = null;
/** What connects again after the pause. */
let timer: number | undefined;

const isVisible = () => document.visibilityState === 'visible';

function update() {
    if (!isInProgress()) refreshAfterChange(); // uploads do this themselves at the end
}

function connect() {
    if (changes !== null && changes.readyState !== EventSource.CLOSED) return;
    const source = new EventSource(urlOf(PATH));
    source.onopen = update; // for what has changed while there was no connection
    source.onmessage = update;
    source.onerror = () => {
        // If the connection was lost, the browser makes a new one. If the server has refused, this shows why.
        if (source.readyState !== EventSource.CLOSED) return;
        update();
        timer = window.setTimeout(connectAgain, PAUSE);
    };
    changes = source;
}

/**
 * Connects when there is an answer again. While kdav starts again, a proxy in front of it refuses everything, and the
 * browser takes that for the last word. If kdav itself refuses, it would only do so again.
 */
async function connectAgain() {
    try {
        await send('HEAD', PATH);
    } catch (failure) {
        if (isVisible() && hasStatus(failure, 0, 502, 503, 504)) timer = window.setTimeout(connectAgain, PAUSE);
        return;
    }
    if (isVisible()) connect();
}

/** Browsers have only a few connections for all pages of a server, so a page that nobody sees must not keep one. */
export function followChanges() {
    const connectIfVisible = () => {
        clearTimeout(timer);
        if (isVisible()) return connect();
        changes?.close();
        changes = null;
    };
    document.addEventListener('visibilitychange', connectIfVisible);
    connectIfVisible();
}
