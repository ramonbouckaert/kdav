/* Keeps the list up to date while others change the folder. The server only says when to load it again. */

import { refreshAfterChange } from './list';
import { isInProgress } from './status';
import { pathOf, urlOf } from './webdav';

let changes: EventSource | null = null;

function update() {
    if (!isInProgress()) refreshAfterChange(); // uploads do this themselves at the end
}

function connect() {
    if (changes !== null && changes.readyState !== EventSource.CLOSED) return;
    const source = new EventSource(`${urlOf(pathOf([]))}?action=watch`);
    source.onopen = update; // for what has changed while there was no connection
    source.onmessage = update;
    source.onerror = () => {
        // If the connection was lost, the browser makes a new one. If the server has refused, this shows why.
        if (source.readyState === EventSource.CLOSED) update();
    };
    changes = source;
}

/** Browsers have only a few connections for all pages of a server, so a page that nobody sees must not keep one. */
export function followChanges() {
    const connectIfVisible = () => {
        if (document.visibilityState === 'visible') return connect();
        changes?.close();
        changes = null;
    };
    document.addEventListener('visibilitychange', connectIfVisible);
    connectIfVisible();
}
