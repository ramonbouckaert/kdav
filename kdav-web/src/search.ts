/*
 * The search box in the header. While there is text in it, the list has what is in the folder, or anywhere beneath it,
 * with these words in its name. The server finds that with SEARCH (RFC 5323).
 */

import { element } from './dom';
import { type Rows, showFolder, showOther } from './list';
import { header, table } from './page';
import { currentOrder, fold, linkOf, prepare } from './rows';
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
        void showOther(results);
    },
});

/** Says what the list does not. */
const note = element('p', { id: 'note', role: 'status', hidden: true });

function say(message: string, ...others: Node[]) {
    note.replaceChildren(message, ...others);
    note.hidden = message === '';
}

/** Without the characters that XML cannot have, which no key types but which can be pasted. */
const wordsIn = (some: string) =>
    some.split(/\s+/).map((it) => it.replace(/[\u0000-\u001f\ufffe\uffff]/g, ''));

/** XML needs the last one only in `]]>`. */
const escape = (some: string) =>
    some.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;');

const condition = (word: string) => '<like caseless="yes">'
    + `<prop>${NAME}</prop><literal>%${escape(word.replace(/[\\%_]/g, '\\$&'))}%</literal></like>`;

/** The same order as in the folder. The server needs it, because it sends only the first results. */
function order(): string {
    const { column, isDescending } = currentOrder();
    return `<order caseless="yes"><prop>${columns[column]}</prop>${isDescending ? '<descending/>' : ''}</order>`
        + `<order caseless="yes"><prop>${NAME}</prop></order>`;
}

/** Asks for more than the [limit], to find out whether there are more. One can be the folder itself. */
const query = (words: string[]) => '<?xml version="1.0" encoding="UTF-8"?><searchrequest xmlns="DAV:"><basicsearch>'
    + '<select><prop><getcontentlength/><getlastmodified/></prop></select>'
    + `<from><scope><href>${escape(pathOf([]))}</href><depth>infinity</depth></scope></from>`
    + `<where><and>${words.map(condition).join('')}</and></where>`
    + `<orderby>${order()}</orderby>`
    + `<limit><nresults>${limit + 2}</nresults></limit></basicsearch></searchrequest>`;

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
        href: relative,
        textContent: name + suffix,
    });
    const size = valueOf('getcontentlength');
    const time = valueOf('getlastmodified');
    const row = element(
        'tr',
        {},
        element('td', {}, link, ...names.length === 0 ? [] : [
            element('span', { className: 'place', textContent: `${names.join('/')}/` }),
        ]),
        element('td', {}, size || '-'),
        element('td', {}, time === '' ? '-' : new Date(time).toISOString().replace(/T(.{8}).*/, ' $1Z')),
    );
    prepare(row);
    return row;
}

/** The last results of the server, by their HTML before anything has changed that. */
let known = new Map<string, HTMLTableRowElement>();

/** What the last results were for, if they were all that there are. */
let complete: { words: string[]; order: string; time: number } | null = null;

const hasAll = (name: string, words: string[]) => words.every((it) => fold(name).includes(fold(it)));

/** The results for these words, if they must all be among the last ones. */
function narrowed(words: string[]): HTMLTableRowElement[] | null {
    if (complete === null || complete.order !== order() || performance.now() - complete.time > FRESH) return null;
    if (!complete.words.every((old) => words.some((it) => hasAll(it, [old])))) return null;
    const rows = [...known.values()].filter((row) => hasAll(nameOf(linkOf(row)), words));
    return rows.length <= FEW ? rows : null; // the last ones can be more
}

/** What the note says about the results for [text] that the list has, if it has any. */
let summary: [message: string, ...others: Node[]] = [''];

function sayCount(count: number) {
    if (count === 0) summary = [`Nothing here has “${text}” in its name.`];
    else if (count <= limit) summary = [''];
    else summary = [`There are more than these ${limit}. `, ...limit < MANY ? [more] : []];
    say(...summary);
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
        const isForFolder = (row: HTMLTableRowElement) => isFolder(linkOf(row));
        const shown = rows.slice(0, limit);
        known = new Map([...shown.filter(isForFolder), ...shown.filter((it) => !isForFolder(it))].map((row) => {
            const html = row.outerHTML;
            return [html, known.get(html) ?? row];
        }));
        return [...known.values()];
    } catch (failure) {
        if (!signal.aborted) say(...summary); // instead of that it is searching
        throw failure;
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
    summary = [''];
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
    header.prepend(box);
    table.after(note);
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
    input.value = history.state?.search ?? '';
    clear.hidden = input.value === '';
    update();
}
