/* The list of what is in the folder. The server writes it, and this keeps it current. */

import { restoreSelection } from './selection';
import { report } from './status';
import { send } from './webdav';

const table = document.querySelector<HTMLTableElement>('#list')!;
const list = table.tBodies[0];
const allowed = table.dataset.can!.split(' ');

/** What loads the list at the moment, if anything does. */
let refreshing: Promise<void> | null = null;
/** Whether something can have changed since that has asked the server. */
let isOutdated = false;

export const mayAdd = allowed.includes('add');
export const mayRemove = allowed.includes('remove');

const timeFormat = new Intl.DateTimeFormat('en-US', {
    year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

/** The server writes times as they are where it is. This shows those in [rows] as they are here, in the same way. */
export function showLocalTimes(rows: Iterable<HTMLTableRowElement> = list.rows) {
    for (const time of [...rows].flatMap((row) => [...row.querySelectorAll('time')])) {
        const parts = Object.fromEntries(
            timeFormat.formatToParts(new Date(time.dateTime)).map((it) => [it.type, it.value]),
        );
        time.textContent = `${parts.day} ${parts.month} ${parts.year} ${parts.hour}:${parts.minute}`;
    }
}

/**
 * Loads the rows of the list, unless the signal says that nobody needs them any more. Rows that are the same as before
 * should be the same elements, which then stay where they are.
 */
export type Rows = (signal: AbortSignal) => Promise<HTMLTableRowElement[]>;

/** What was in the folder when the server was last asked, and the entity tag that it has given that. */
let known = { rows: [...list.rows], etag: `"${table.dataset.version}"` };

/** What is in the folder. The server sends only what has changed, or everything if it does not know any more. */
const members: Rows = async (signal) => {
    const query = new URLSearchParams(location.search); // which has the order
    query.set('action', 'rows');
    const headers = { 'If-None-Match': known.etag, 'A-IM': 'kdav-rows' };
    const response = await send('GET', `${location.pathname}?${query}`, headers, { signal });
    if (response.status === 304) return known.rows;
    const page = new DOMParser().parseFromString(`<table>${await response.text()}</table>`, 'text/html');
    const rows = [...page.querySelectorAll('tr')].flatMap((row) => {
        if (row.dataset.keep === undefined) return [row];
        const [first, last] = row.dataset.keep.split('-').map(Number);
        return known.rows.slice(first, last + 1); // the rows that the server says are the same
    });
    known = { rows, etag: response.headers.get('ETag') ?? '' };
    return rows;
};

/** What the list shows. */
let source = members;
let loading = new AbortController();

/** Shows other rows in the list, until [showFolder]. */
export function showOther(rows: Rows): Promise<void> {
    source = rows;
    loading.abort();
    return refresh();
}

export const showFolder = () => showOther(members);

/** Shows what is there now. Only one request at a time does this, so that no older answer comes last. */
export function refresh(): Promise<void> {
    isOutdated = true;
    refreshing ??= loadUntilCurrent();
    return refreshing;
}

async function loadUntilCurrent() {
    while (isOutdated) {
        isOutdated = false;
        loading = new AbortController();
        const { signal } = loading;
        try {
            const rows = await source(signal);
            if (!signal.aborted) show(rows);
        } catch (failure) {
            if (!signal.aborted) report(source === members ? 'This folder' : 'The search', failure);
        }
    }
    refreshing = null;
}

/** Changes the list to these rows. A link that has the keyboard focus keeps it, if it is still there. */
function show(rows: HTMLTableRowElement[]) {
    const old = new Set(list.rows);
    const added = rows.filter((it) => !old.has(it));
    const href = document.activeElement?.closest('#list tbody a')?.getAttribute('href');
    const current = new Set(rows);
    for (const row of old) if (!current.has(row)) row.remove();
    // What is in the right place already is not touched.
    let next: Element | null = list.rows[0] ?? null;
    for (const row of rows) {
        if (row === next) next = row.nextElementSibling;
        else list.insertBefore(row, next);
    }
    showLocalTimes(added);
    restoreSelection();
    if (!href || document.activeElement?.closest('#list tbody a')) return;
    rows.map((it) => it.querySelector('a')!).find((it) => it.getAttribute('href') === href)
        ?.focus({ preventScroll: true });
}
