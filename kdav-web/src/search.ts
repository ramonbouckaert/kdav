/*
 * The search box in the header. While there is text in it, the list has what is in the folder, or anywhere beneath it,
 * with these words in its name. The server finds that with SEARCH (RFC 5323).
 */

import { element } from './dom';
import { type Rows, refresh, showFolder, showOther } from './list';
import { selectNext } from './selection';
import { decodedNames, isFolder, nameOf, pathOf, send } from './webdav';

/** In milliseconds. Nobody needs the results for what they have typed only a part of. */
const DELAY = 200;

/** How many results there are at first. Most people type more instead of reading so many. */
const FEW = 200;

/** How many there can be if somebody wants more. Others would be slow to show, and nobody would read them. */
const MANY = 1000;

/** How long results are good enough to look for more words in them, in milliseconds. */
const FRESH = 10_000;

const DAV = 'DAV:';

/** What kdav calls the property with the name. */
const NAME = '<k:name xmlns:k="tag:bouckaert.io,2026:kdav"/>';

/** The properties for the columns of the list, by what the links in its head call them. */
const columns: Record<string, string> = { N: NAME, S: '<getcontentlength/>', M: '<getlastmodified/>' };

/** What the list has the results for. */
let text = '';
let limit = FEW;
let timer: number | undefined;

export const isSearching = () => text !== '';

const input = element('input', {
    type: 'text',
    placeholder: 'Search this folder',
    ariaLabel: 'Search this folder',
    maxLength: 200,
    autocomplete: 'off',
    spellcheck: false,
});
const clear = element('button', {
    type: 'button', textContent: '✕', title: 'Clear', ariaLabel: 'Clear the search', hidden: true,
});
const box = element('span', { id: 'search' }, input, clear);

const more = element('button', {
    type: 'button',
    textContent: 'Show more',
    onclick: () => {
        limit = MANY;
        void refresh();
    },
});

/** Says what the list does not. */
const note = element('p', { id: 'note', role: 'status', hidden: true });

function say(message: string, ...others: Node[]) {
    note.replaceChildren(message, ...others);
    note.hidden = message === '';
}

/** Without the characters that XML cannot have, which no key types but which can be pasted. */
const wordsIn = (some: string) => some.replace(/[\u0000-\u001f\ufffe\uffff]/g, '').split(/\s+/);

const escape = (some: string) => some.replaceAll('&', '&amp;').replaceAll('<', '&lt;');

const condition = (word: string) => '<like caseless="yes">'
    + `<prop>${NAME}</prop><literal>%${escape(word.replace(/[\\%_]/g, '\\$&'))}%</literal></like>`;

/** Like the server puts a folder in order: the newest come first, unless the address says something else. */
function order(): string {
    const parameters = new URLSearchParams(location.search);
    const column = columns[parameters.get('C') ?? ''];
    const isDescending = column === undefined || parameters.get('O') === 'D';
    return `<order caseless="yes"><prop>${column ?? columns.M}</prop>${isDescending ? '<descending/>' : ''}</order>`
        + `<order caseless="yes"><prop>${NAME}</prop></order>`;
}

/** Asks for more than the [limit], to find out whether there are more. One can be the folder itself. */
const query = (words: string[]) => '<?xml version="1.0" encoding="UTF-8"?><searchrequest xmlns="DAV:"><basicsearch>'
    + '<select><prop><getcontentlength/><getlastmodified/></prop></select>'
    + `<from><scope><href>${escape(pathOf([]))}</href><depth>infinity</depth></scope></from>`
    + `<where><and>${words.map(condition).join('')}</and></where>`
    + `<orderby>${order()}</orderby>`
    + `<limit><nresults>${limit + 2}</nresults></limit></basicsearch></searchrequest>`;

/** Like `944 B` or `53.7 KiB`, as the server writes it. */
function sizeText(bytes: number): string {
    if (bytes < 1024) return `${bytes} B`;
    let size = bytes / 1024;
    let unit = 0;
    for (; size >= 1024 - 0.05; unit++) size /= 1024; // it would be rounded to 1024.0
    return `${size.toFixed(1)} ${'KMGTPE'[unit]}iB`;
}

/** The same row that the server writes for a folder, with the folder that this is in. Null for the searched one. */
function rowFor(response: Element): HTMLTableRowElement | null {
    const valueOf = (name: string) => response.getElementsByTagNameNS(DAV, name)[0]?.textContent ?? '';
    const path = valueOf('href');
    const isForFolder = path.endsWith('/');
    const names = decodedNames(path).slice(decodedNames(location.pathname).length);
    const name = names.pop();
    if (name === undefined) return null;
    const suffix = isForFolder ? '/' : '';
    // What the server would write too: relative, but without a colon, which would end the scheme of a URL.
    const relative = path.split('/').slice(-names.length - 1 - suffix.length).join('/').replaceAll(':', '%3A');
    const link = element('a', {
        href: isForFolder ? relative + location.search : relative,
        textContent: name + suffix,
    });
    const size = valueOf('getcontentlength');
    const time = valueOf('getlastmodified');
    return element(
        'tr',
        {},
        element('td', {}, link, ...names.length === 0 ? [] : [
            element('span', { className: 'place', textContent: `${names.join('/')}/` }),
        ]),
        element('td', {}, size === '' ? '-' : sizeText(Number(size))),
        element('td', {}, time === '' ? '-' : new Date(time).toISOString().replace(/T(.{5}).*/, ' $1Z')),
    );
}

/** The last results of the server, by their HTML before anything has changed that. */
let known = new Map<string, HTMLTableRowElement>();

/** What the last results were for, if they were all that there are. */
let complete: { words: string[]; order: string; time: number } | null = null;

/** Makes texts the same that differ only by case. The server does the same (`foldCase`). */
const fold = (some: string) => [...some].map((it) => {
    if (it === 'ı') return it;
    if (it === 'ẞ') return 'ss';
    return [...it.toUpperCase()].map((upper) => upper.toLowerCase()).join('');
}).join('');

const hasAll = (name: string, words: string[]) => words.every((it) => fold(name).includes(fold(it)));

/** The results for these words, if they must all be among the last ones. */
function narrowed(words: string[]): HTMLTableRowElement[] | null {
    if (complete === null || complete.order !== order() || performance.now() - complete.time > FRESH) return null;
    if (!complete.words.every((old) => words.some((it) => hasAll(it, [old])))) return null;
    const rows = [...known.values()].filter((row) => hasAll(nameOf(row.querySelector('a')!), words));
    return rows.length <= FEW ? rows : null; // the last ones can be more
}

function sayCount(count: number) {
    if (count === 0) say(`Nothing here has “${text}” in its name.`);
    else if (count <= limit) say('');
    else say(`There are more than these ${limit}. `, ...limit < MANY ? [more] : []);
}

/** Has the server find everything whose name has all of the words in [text]. Folders come first, as always. */
const results: Rows = async (signal) => {
    const isSlow = setTimeout(() => say('Searching…'), 500);
    complete = null;
    const request = { words: wordsIn(text), order: order(), time: performance.now() };
    try {
        const response = await send('SEARCH', pathOf([]), { 'Content-Type': 'application/xml' }, {
            body: query(request.words), signal,
        });
        const found = new DOMParser().parseFromString(await response.text(), 'text/xml');
        const rows = [...found.getElementsByTagNameNS(DAV, 'response')].map(rowFor).filter((it) => it !== null);
        if (signal.aborted) return [];
        sayCount(rows.length);
        if (rows.length <= limit) complete = request;
        const isForFolder = (row: HTMLTableRowElement) => isFolder(row.querySelector('a')!);
        const shown = rows.slice(0, limit);
        known = new Map([...shown.filter(isForFolder), ...shown.filter((it) => !isForFolder(it))].map((row) => {
            const html = row.outerHTML;
            return [html, known.get(html) ?? row];
        }));
        return [...known.values()];
    } finally {
        clearTimeout(isSlow);
    }
};

/** Shows the results for what is in the box, or the folder if that is nothing. */
function update() {
    clearTimeout(timer);
    const isChanged = text !== input.value.trim();
    text = input.value.trim();
    if (!isChanged) return;
    // So that it is still there after opening one of the results and coming back.
    history.replaceState({ search: text }, '');
    limit = FEW;
    if (!isSearching()) {
        say('');
        return void showFolder();
    }
    const rows = narrowed(wordsIn(text));
    if (rows === null) return void showOther(results);
    sayCount(rows.length);
    void showOther(results, rows);
}

function clearSearch() {
    input.value = '';
    clear.hidden = true;
    input.focus();
    update();
}

export function addSearch() {
    document.querySelector('h1')!.prepend(box);
    document.querySelector('#list')!.after(note);
    clear.onclick = clearSearch;
    input.addEventListener('input', () => {
        clear.hidden = input.value === '';
        clearTimeout(timer);
        if (input.value.trim() === '') update();
        else timer = window.setTimeout(update, DELAY);
    });
    input.addEventListener('keydown', (event) => {
        if (event.isComposing) return;
        if (event.key === 'Escape') clearSearch();
        if (event.key === 'Enter') update();
        if (event.key !== 'ArrowDown') return;
        event.preventDefault();
        selectNext('below');
    });
    // The links that sort the list would load the page again, without the search.
    addEventListener('click', (event) => {
        const link = (event.target as Element).closest<HTMLAnchorElement>('#list thead a');
        const isPlain = !event.ctrlKey && !event.metaKey && !event.shiftKey;
        if (link === null || !isSearching() || event.defaultPrevented || !isPlain) return;
        event.preventDefault();
        history.replaceState(history.state, '', link.search);
        void refresh();
    });
    input.value = history.state?.search ?? '';
    clear.hidden = input.value === '';
    update();
}
