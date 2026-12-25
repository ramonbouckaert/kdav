/* The list of what is in the folder. The server writes it, and this adds what only works with a script. */

import { element } from './dom';
import { report } from './status';
import { send } from './webdav';

/** A button in every row, for what the link of that row leads to. */
export interface RowAction {
    symbol: string;
    name: string;
    run: (link: HTMLAnchorElement) => Promise<void>;
}

const table = document.querySelector<HTMLTableElement>('#list')!;
const allowed = table.dataset.can!.split(' ');
let actions: RowAction[] = [];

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

function completeRows() {
    table.querySelectorAll('time').forEach(showLocalTime);
    if (actions.length === 0) return;
    for (const row of table.tBodies[0].rows) {
        const cell = row.insertCell();
        cell.className = 'actions';
        if (row.className === 'parent') continue;
        const link = row.querySelector('a')!;
        cell.append(...actions.map(({ symbol, name, run }) => element('button', {
            type: 'button',
            textContent: symbol,
            title: name,
            ariaLabel: `${name} ${link.title}`,
            onclick: () => void run(link),
        })));
    }
}

/** Completes the list that came with the page. */
export function completeList(rowActions: RowAction[]) {
    actions = rowActions;
    if (actions.length > 0) table.tHead!.rows[0].append(element('th', { className: 'actions' }));
    completeRows();
}

/** Shows what is in the folder now. */
export async function refresh() {
    try {
        const response = await send('GET', location.pathname + location.search);
        const page = new DOMParser().parseFromString(await response.text(), 'text/html');
        table.tBodies[0].replaceWith(page.querySelector('#list tbody')!);
        completeRows();
    } catch (failure) {
        report('This folder', failure);
    }
}
