/* What the rows of the list say, and which order that gives. */

import { isFolder, nameOf } from './webdav';

export type Row = HTMLTableRowElement;

/** What a row is put in order by. Sizes and times that nobody may know come before all others. */
interface Entry {
    isParent: boolean;
    isFolder: boolean;
    name: string;
    folded: string;
    size: number;
    time: number;
}

const entries = new WeakMap<Row, Entry>();

const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

export const linkOf = (row: Row) => row.querySelector('a')!;

/** Makes texts the same that differ only by case. The server does the same (`foldCase`). */
export function fold(some: string): string {
    if (/^[\x00-\x7f]*$/.test(some)) return some.toLowerCase();
    return [...some].map((it) => {
        if (it === 'ı') return it;
        if (it === 'ẞ') return 'ss';
        return [...it.toUpperCase()].map((upper) => upper.toLowerCase()).join('');
    }).join('');
}

/** Like `944 B` or `53.7 KiB`. */
function sizeText(bytes: number): string {
    if (bytes < 1024) return `${bytes} B`;
    let size = bytes / 1024;
    let unit = 0;
    for (; size >= 1024 - 0.05; unit++) size /= 1024; // it would be rounded to 1024.0
    return `${size.toFixed(1)} ${'KMGTPE'[unit]}iB`;
}

/** Like `26 Dec 2026 16:27`, as it is where the user is. */
function timeText(time: number): string {
    const date = new Date(time);
    const twoDigits = (it: number) => `${it}`.padStart(2, '0');
    return `${twoDigits(date.getDate())} ${MONTHS[date.getMonth()]} ${date.getFullYear()} `
        + `${twoDigits(date.getHours())}:${twoDigits(date.getMinutes())}`;
}

/**
 * Has a new row show its size and time for people. The server writes how many bytes there are, and times like
 * `2026-12-26 16:27:54Z`, so that they can be put in order.
 */
export function prepare(row: Row) {
    const [, sizeCell, timeCell] = row.cells;
    const link = linkOf(row);
    const name = nameOf(link) ?? '';
    const entry = {
        isParent: row.className === 'parent',
        isFolder: isFolder(link),
        name,
        folded: fold(name),
        size: sizeCell.textContent === '-' ? -1 : Number(sizeCell.textContent),
        time: timeCell.textContent === '-' ? -Infinity : Date.parse(timeCell.textContent.replace(' ', 'T')),
    };
    entries.set(row, entry);
    if (entry.size >= 0) sizeCell.textContent = sizeText(entry.size);
    if (entry.time > -Infinity) timeCell.textContent = timeText(entry.time);
}

const compare = <T extends string | number>(a: T, b: T) => a < b ? -1 : a > b ? 1 : 0;
const byName = (a: Entry, b: Entry) => compare(a.folded, b.folded) || compare(a.name, b.name);

/** By what the links in the head of the list call the columns. */
const columns: Record<string, (a: Entry, b: Entry) => number> = {
    N: byName,
    S: (a, b) => a.size - b.size,
    M: (a, b) => compare(a.time, b.time),
};

/** The order that the address of the page says. Without one, the newest come first. The server knows the same ones. */
export function currentOrder() {
    const parameters = new URLSearchParams(location.search);
    const column = parameters.get('C') ?? '';
    const isKnown = Object.hasOwn(columns, column);
    const isDescending = !isKnown || parameters.get('O') === 'D';
    return {
        column: isKnown ? column : 'M',
        isDescending,
        /** For links to other folders, which keep the order. */
        query: isKnown ? `?C=${column}&O=${isDescending ? 'D' : 'A'}` : '',
    };
}

/** Puts [rows] in the current order. The parent directory comes first, and then the folders. */
export function inOrder(rows: Row[]): Row[] {
    const { column, isDescending } = currentOrder();
    const byColumn = columns[column];
    return rows.map((row) => ({ row, entry: entries.get(row)! })).sort(({ entry: a }, { entry: b }) =>
        Number(b.isParent) - Number(a.isParent) || Number(b.isFolder) - Number(a.isFolder)
        || (isDescending ? byColumn(b, a) : byColumn(a, b)) || byName(a, b)).map(({ row }) => row);
}

/** Has the links to folders keep the current order. */
export function updateLinks(rows: Iterable<Row>) {
    const { query } = currentOrder();
    for (const row of rows) {
        if (!entries.get(row)!.isFolder) continue;
        const link = linkOf(row);
        const href = link.getAttribute('href')!;
        const wanted = href.replace(/\?.*/, '') + query;
        if (href !== wanted) link.setAttribute('href', wanted);
    }
}
