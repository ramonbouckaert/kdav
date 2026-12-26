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

/** How long rows from elsewhere stay until another change loads them again, because that takes much more. In ms. */
const PAUSE = 10_000;
/** When they were last loaded because of a change. */
let refreshed = -Infinity;
/** What loads them again after the pause. */
let timer: number | undefined;

export const mayAdd = allowed.includes('add');
export const mayRemove = allowed.includes('remove');

const timeFormat = new Intl.DateTimeFormat('en-US', {
    year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
});

/** The server writes times like `2026-12-26 16:27Z`. This shows those in [rows] as they are here. */
export function showLocalTimes(rows: Iterable<HTMLTableRowElement> = list.rows) {
    for (const { cells: [, , cell] } of rows) {
        const [, date, time] = /^(\S+) (\S+Z)$/.exec(cell.textContent) ?? [];
        if (date === undefined) continue; // there is none, or it has been changed already
        const parts = Object.fromEntries(
            timeFormat.formatToParts(new Date(`${date}T${time}`)).map((it) => [it.type, it.value]),
        );
        cell.textContent = `${parts.day} ${parts.month} ${parts.year} ${parts.hour}:${parts.minute}`;
    }
    table.classList.add('local');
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

/** Shows other rows in the list, until [showFolder]. If they are [loaded] already, it does not load them now. */
export function showOther(rows: Rows, loaded?: HTMLTableRowElement[]): Promise<void> {
    source = rows;
    loading.abort();
    if (loaded !== undefined) {
        show(loaded);
        return Promise.resolve();
    }
    const isDone = refresh();
    refreshed = -Infinity; // this was no change, so the next one shows at once
    return isDone;
}

export const showFolder = () => showOther(members);

/** Shows what is there now. Only one request at a time does this, so that no older answer comes last. */
export function refresh(): Promise<void> {
    clearTimeout(timer);
    timer = undefined;
    refreshed = performance.now();
    isOutdated = true;
    refreshing ??= loadUntilCurrent();
    return refreshing;
}

/** Shows what is there after somebody may have changed the folder, but does not load other rows all the time. */
export function refreshAfterChange() {
    const pause = source === members ? 0 : refreshed + PAUSE - performance.now();
    if (pause <= 0) void refresh();
    else timer ??= window.setTimeout(() => {
        timer = undefined;
        if (document.visibilityState === 'visible') refreshAfterChange(); // or it is loaded when somebody comes back
    }, pause);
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
