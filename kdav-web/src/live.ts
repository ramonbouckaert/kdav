/* Keeps the list up to date while others change the folder. The server only says when to load it again. */

import { refreshAfterChange } from './list';
import { isInProgress } from './status';
import { type Failure, pathOf, send, urlOf } from './webdav';

const PATH = `${pathOf([])}?action=watch`;

/** How long to wait after a refusal, in milliseconds. Browsers do not wait much longer after a lost connection. */
const PAUSE = 3000;

let changes: EventSource | null = null;
/** What connects again after the pause. */
let timer: number | undefined;
/** The status of the last refusal since there was a connection. */
let refusal: number | null = null;

const isVisible = () => document.visibilityState === 'visible';

function update() {
    if (!isInProgress()) refreshAfterChange(); // uploads do this themselves at the end
}

function connect() {
    if (changes !== null && changes.readyState !== EventSource.CLOSED) return;
    const source = new EventSource(urlOf(PATH));
    source.onopen = () => {
        refusal = null;
        update(); // for what has changed while there was no connection
    };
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
 * Connects when nothing refuses that any more, which browsers do not try. A proxy refuses everything while kdav starts
 * again, and kdav if the folder is gone, which can come back.
 */
async function connectAgain() {
    try {
        await send('HEAD', PATH);
    } catch (failure) {
        if (!isVisible()) return;
        const { status } = failure as Failure;
        if (status !== refusal) update(); // so that the page says this reason, and not the one before
        refusal = status;
        // The browser can ask for a password each time, which nobody wants to see again and again.
        if (status !== 401) timer = window.setTimeout(connectAgain, PAUSE);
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
