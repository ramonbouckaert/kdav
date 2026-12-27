/* The list of what is in the folder. The server sends it, and this puts it in order and keeps it current. */

import { arrivals, list, table } from './page';
import { inOrder, linkOf, prepare, type Row, updateLinks } from './rows';
import { restoreSelection } from './selection';
import { forgetClosed, listIsCurrent, reportList } from './status';
import { Failure, send } from './webdav';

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

/**
 * Loads the rows of the list, unless the signal says that nobody needs them any more. Rows that are the same as before
 * should be the same elements, which then stay where they are.
 */
export type Rows = (signal: AbortSignal) => Promise<Row[]>;

/** What was in the folder when the server was last asked, in the order in which it came, and the version. */
let known: { rows: Row[]; version: string } = { rows: [], version: '' };

/** Takes the version from the end of what has come. Without that, the connection was lost before everything was there. */
function takeVersion(rows: Row[]): string | undefined {
    const version = rows.at(-1)?.dataset.version;
    if (version !== undefined) rows.pop();
    return version;
}

/** What is in the folder. The server sends only what has changed, or everything if it does not know any more. */
const members: Rows = async (signal) => {
    await loaded;
    const response = await send('GET', `${location.pathname}?action=rows&since=${known.version}`, {}, { signal });
    const page = new DOMParser().parseFromString(`<table>${await response.text()}</table>`, 'text/html');
    const answer = [...page.querySelectorAll('tr')];
    const version = takeVersion(answer);
    if (version === undefined) throw new Failure(0);
    const rows = answer.flatMap((row) => {
        if (row.dataset.keep === undefined) {
            prepare(row);
            return [row];
        }
        const [first, last] = row.dataset.keep.split('-').map(Number);
        return known.rows.slice(first, last + 1); // the rows that the server says are the same
    });
    known = { rows, version };
    return inOrder(rows);
};

/** What the list shows. */
let source = members;
let loading = new AbortController();

/** Shows other rows in the list, until [showFolder]. If they have been [found] already, it does not load them. */
export function showOther(rows: Rows, found?: Row[]): Promise<void> {
    source = rows;
    loading.abort();
    forgetClosed();
    if (found !== undefined) {
        show(found);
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
            if (signal.aborted) continue;
            show(rows);
            listIsCurrent();
        } catch (failure) {
            if (!signal.aborted) reportList(source === members ? 'This folder' : 'The search', failure);
        }
    }
    refreshing = null;
}

/** In milliseconds. People see that the list grows, but showing it takes time too. */
const STEP = 1000;

/** If nothing comes for this long, the connection is lost. Chromium does not say so. In milliseconds. */
const SILENCE = 10_000;

/**
 * Shows what comes with the page, before all of it is there. Every step has as much as all before it together, or else
 * a long list would be laid out again and again. If the server is slower than that, there is a step every second. If
 * the end is missing, there is no version, and then the next refresh loads everything.
 */
export const loaded = new Promise<void>((resolve) => {
    let nextStep: number | undefined;
    let silence: number | undefined;

    const take = (isEnd: boolean) => {
        clearTimeout(nextStep);
        nextStep = undefined;
        const rows = [...arrivals.rows];
        const version = isEnd ? takeVersion(rows) : undefined;
        if (version === undefined) rows.pop(); // it can be incomplete
        for (const row of rows) {
            row.remove();
            prepare(row);
        }
        known = { rows: known.rows.concat(rows), version: version ?? '' };
        if (source === members) show(inOrder(known.rows));
        if (!isEnd) return;
        clearTimeout(silence);
        observer.disconnect();
        arrivals.remove();
        resolve();
    };

    const check = () => {
        clearTimeout(silence);
        silence = window.setTimeout(() => take(true), SILENCE);
        const isEnd = document.readyState !== 'loading'
            || (arrivals.lastElementChild as Row | null)?.dataset.version !== undefined;
        if (isEnd || arrivals.childElementCount > Math.max(known.rows.length, 1)) take(isEnd);
        else nextStep ??= window.setTimeout(() => take(false), STEP);
    };

    const observer = new MutationObserver(check);
    observer.observe(arrivals, { childList: true });
    document.addEventListener('DOMContentLoaded', () => arrivals.isConnected && check());
    check();
});

/** Puts the list in the order that the address says now. */
export function reorder() {
    if (source === members) show(inOrder(known.rows));
    else void refresh();
}

/** Changes the list to these rows. A link that has the keyboard focus keeps it, if it is still there. */
function show(rows: Row[]) {
    updateLinks(rows);
    const path = document.activeElement?.closest<HTMLAnchorElement>('#list tbody a')?.pathname;
    const current = new Set(rows);
    for (const row of [...list.rows]) if (!current.has(row)) row.remove();
    // What is in the right place already is not touched.
    let next: Element | null = list.rows[0] ?? null;
    for (const row of rows) {
        if (row === next) next = row.nextElementSibling;
        else list.insertBefore(row, next);
    }
    restoreSelection();
    if (!path || document.activeElement?.closest('#list tbody a')) return;
    rows.map(linkOf).find((it) => it.pathname === path)?.focus({ preventScroll: true });
}
