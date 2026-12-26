/* Which entries of the list are selected. Rows are replaced when the list changes, so this remembers their URLs. */

let selected = new Set<string>();
/** Where a selection with the Shift key starts. */
let anchor: string | null = null;

type Direction = 'above' | 'below';

/** What the arrow keys have added to the selection since it was made, all in one direction. */
let added: { direction: Direction; urls: string[] } = { direction: 'below', urls: [] };

const urlIn = (link: HTMLAnchorElement) => link.getAttribute('href')!;

/** The rows of all entries. The parent directory is one of them. */
const rows = () => [...document.querySelectorAll<HTMLTableRowElement>('#list tbody tr')];

const linkOf = (row: HTMLTableRowElement) => row.querySelector('a')!;

/** The link of the entry that [target] is in, if it is in one. */
export function linkAt(target: Element): HTMLAnchorElement | null {
    const row = target.closest<HTMLTableRowElement>('#list tbody tr');
    return row && linkOf(row);
}

export const isParent = (link: HTMLAnchorElement) => link.closest('tr.parent') !== null;

export const isSelected = (link: HTMLAnchorElement) => selected.has(urlIn(link));

/** From top to bottom. */
export const selectedLinks = () => rows().map(linkOf).filter(isSelected);

function show() {
    for (const row of rows()) {
        const value = isSelected(linkOf(row)) ? 'true' : null;
        if (row.getAttribute('aria-selected') !== value) row.ariaSelected = value;
    }
}

/** Selects these entries, and no others. The parent directory is only selected if it is the only one. */
export function select(links: HTMLAnchorElement[]) {
    const members = links.filter((it) => !isParent(it));
    selected = new Set((members.length > 0 ? members : links).map(urlIn));
    added.urls = [];
    show();
}

/** Selects only this entry. The next selection with the Shift key starts at it. */
export function selectOnly(link: HTMLAnchorElement) {
    anchor = urlIn(link);
    select([link]);
}

/** Selects an entry in addition to the others, or no longer. */
export function toggle(link: HTMLAnchorElement) {
    const others = selectedLinks().filter((it) => it !== link);
    if (isParent(link) && others.length > 0) return;
    anchor = urlIn(link);
    select(isSelected(link) ? others : [...others, link]);
}

/** Selects everything from where the selection has started to this entry. */
export function selectUpTo(link: HTMLAnchorElement) {
    const links = rows().map(linkOf);
    const start = links.findIndex((it) => urlIn(it) === anchor);
    if (start < 0) return selectOnly(link);
    const end = links.indexOf(link);
    select(links.slice(Math.min(start, end), Math.max(start, end) + 1));
}

export const selectAll = () => select(rows().map(linkOf).filter((it) => !isParent(it)));

/** The entry right above everything that is selected, or right below it. */
function linkNextTo(direction: Direction): HTMLAnchorElement | undefined {
    const links = rows().map(linkOf);
    if (direction === 'below') return links[links.findLastIndex(isSelected) + 1];
    const top = links.findIndex(isSelected);
    return top < 0 ? links.at(-1) : links[top - 1];
}

/** The first or the last entry that is selected. */
const outermost = (direction: Direction) => selectedLinks().at(direction === 'above' ? 0 : -1);

/** Gives an entry the keyboard focus, so that the Enter key opens it. */
function focus(link: HTMLAnchorElement | undefined) {
    link?.focus({ preventScroll: true });
    link?.closest('tr')!.scrollIntoView({ block: 'nearest' });
}

/** Selects only the next entry in this [direction]. If there is none, the last one before that stays. */
export function selectNext(direction: Direction) {
    const link = linkNextTo(direction) ?? outermost(direction);
    if (link) selectOnly(link);
    focus(link);
}

/** Selects the next entry in this [direction] too. If the last one was added in the other direction, that is undone. */
export function extendSelection(direction: Direction) {
    if (selectedLinks().every(isParent)) return selectNext(direction); // there is nothing to extend
    if (added.urls.length > 0 && added.direction !== direction) {
        selected.delete(added.urls.pop()!);
    } else {
        const link = linkNextTo(direction);
        if (link && !isParent(link)) {
            selected.add(urlIn(link));
            added = { direction, urls: [...added.urls, urlIn(link)] };
        }
    }
    show();
    focus(outermost(added.direction));
}

/** The entries that are at least partly between these heights in the window. */
export const linksBetween = (top: number, bottom: number) => rows().filter((row) => {
    const box = row.getBoundingClientRect();
    return box.top < bottom && box.bottom > top;
}).map(linkOf);

/** Must be called after rows were replaced. What is gone is not selected any more, even if it comes back. */
export function restoreSelection() {
    selected = new Set(selectedLinks().map(urlIn));
    added.urls = added.urls.filter((it) => selected.has(it));
    show();
}
