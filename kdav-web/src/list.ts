/* The list of what is in the folder. The server writes it, and this keeps it current. */

import { restoreSelection } from './selection';
import { report } from './status';
import { send } from './webdav';

const table = document.querySelector<HTMLTableElement>('#list')!;
const allowed = table.dataset.can!.split(' ');

/** The rows as the server wrote them, with its own times. */
let written = table.tBodies[0].innerHTML;
/** What loads the list at the moment, if anything does. */
let refreshing: Promise<void> | null = null;
/** Whether something can have changed since that has asked the server. */
let isOutdated = false;

export const mayAdd = allowed.includes('add');
export const mayRemove = allowed.includes('remove');

/** The server writes times as they are where it is. This shows them as they are here, in the same way. */
function showLocalTime(time: HTMLTimeElement) {
    const format = new Intl.DateTimeFormat('en-US', {
        year: 'numeric', month: 'short', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
    });
    const parts = Object.fromEntries(format.formatToParts(new Date(time.dateTime)).map((it) => [it.type, it.value]));
    time.textContent = `${parts.day} ${parts.month} ${parts.year} ${parts.hour}:${parts.minute}`;
}

export const showLocalTimes = () => table.querySelectorAll('time').forEach(showLocalTime);

/** Loads the rows of the list as the server writes them, unless the signal says that nobody needs them any more. */
export type Rows = (signal: AbortSignal) => Promise<HTMLTableSectionElement>;

/** What is in the folder. */
const members: Rows = async (signal) => {
    const response = await send('GET', location.pathname + location.search, {}, { signal });
    const page = new DOMParser().parseFromString(await response.text(), 'text/html');
    return page.querySelector<HTMLTableSectionElement>('#list tbody')!;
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

/** Replaces the rows if they are different. A link that has the keyboard focus keeps it, if it is still there. */
function show(rows: HTMLTableSectionElement) {
    if (rows.innerHTML === written) return;
    written = rows.innerHTML;
    const href = document.activeElement?.closest('#list tbody a')?.getAttribute('href');
    table.tBodies[0].replaceWith(rows);
    restoreSelection();
    showLocalTimes();
    if (!href) return;
    [...rows.querySelectorAll('a')].find((it) => it.getAttribute('href') === href)?.focus({ preventScroll: true });
}
