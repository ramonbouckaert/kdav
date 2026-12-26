/*
 * Lets people change the folder that the page shows. Everything here is a WebDAV request for the folder or for
 * something in it. The page also works without this script, but then only to look around.
 */

import { addFolder, download, remove, rename } from './changes';
import { element } from './dom';
import { loaded, mayAdd, mayRemove, reorder } from './list';
import { followChanges } from './live';
import { type MenuItem, showMenu } from './menu';
import { followMouse, isForList } from './mouse';
import { followLongPresses } from './press';
import { addSearch, isSearching } from './search';
import { isParent, isSelected, linkAt, select, selectedLinks, selectOnly } from './selection';
import { isInProgress, statusBox } from './status';
import { uploadDropped, uploadFiles } from './upload';
import { isFolder } from './webdav';

const picker = element('input', {
    type: 'file',
    multiple: true,
    hidden: true,
    onchange: () => {
        void uploadFiles(picker.files!);
        picker.value = ''; // so that the same file can be chosen again
    },
});

/** What people can do with the entries that these links lead to. Nothing here is ever done to the parent directory. */
function itemsFor(links: HTMLAnchorElement[]): MenuItem[] {
    if (links.some(isParent)) return [];
    const items: MenuItem[] = [];
    if (links.length === 1) {
        const [link] = links;
        if (!isFolder(link)) items.push({ name: 'Download', run: () => download(link) });
        // Renaming removes the old name and adds the new one, so it needs both.
        if (mayAdd && mayRemove) items.push({ name: 'Rename', keys: ['r'], run: () => rename(link) });
    }
    if (links.length > 0 && mayRemove) {
        items.push({ name: 'Delete', keys: ['delete', 'backspace'], run: () => remove(links) });
    }
    return items;
}

/**
 * What people can do with the folder itself. A long list leaves no room beside it, so rows have this too, but not the
 * results of a search, which would not show what is new.
 */
const itemsForFolder = (): MenuItem[] => !mayAdd || isSearching() ? [] : [
    { name: 'Upload files', run: () => picker.click() },
    { name: 'New folder', run: addFolder },
];

document.body.append(statusBox);
if (mayAdd) document.body.append(picker);
void loaded.then(followChanges); // which asks for what has changed since then
followMouse();
followLongPresses();
addSearch();

addEventListener('contextmenu', (event) => {
    const target = event.target as Element;
    const isFromMouse = event.button === 2;
    if (isFromMouse && event.shiftKey) return; // a way to the browser's own menu, which Firefox has anyway
    if (target.closest('dialog, #status, #search')) return; // not in the list, and people may want to paste text
    if (target.closest('#menu')) return event.preventDefault();
    // Some browsers make this a PointerEvent, which knows about fingers.
    const isFromKeyboard = !isFromMouse && (event as PointerEvent).pointerType !== 'touch';
    const link = linkAt(target);
    if (link === null) {
        if (!isFromKeyboard) select([]);
    } else if (!isSelected(link)) selectOnly(link);
    const groups = [itemsFor(selectedLinks()), itemsForFolder()].filter((it) => it.length > 0);
    if (groups.length === 0) return;
    event.preventDefault();
    showMenu(groups, event.clientX, event.clientY, isFromKeyboard);
});

addEventListener('keydown', (event) => {
    if (!isForList(event) || event.ctrlKey || event.metaKey || event.altKey) return;
    const item = itemsFor(selectedLinks()).find(({ keys }) => keys?.includes(event.key.toLowerCase()));
    if (item === undefined) return;
    event.preventDefault(); // or the letter would be typed into the question
    item.run();
});

// The links that sort the list would load the page again.
addEventListener('click', (event) => {
    const link = (event.target as Element).closest<HTMLAnchorElement>('#list thead a');
    if (link === null || event.defaultPrevented || event.ctrlKey || event.metaKey || event.shiftKey) return;
    event.preventDefault();
    history.replaceState(history.state, '', link.search);
    reorder();
});

const hasFiles = (data: DataTransfer | null): data is DataTransfer => data !== null && data.types.includes('Files');

addEventListener('dragover', (event) => {
    if (!hasFiles(event.dataTransfer)) return;
    event.preventDefault(); // or the browser would open the file
    event.dataTransfer.dropEffect = mayAdd ? 'copy' : 'none';
    document.body.classList.toggle('dropping', mayAdd);
});

addEventListener('dragleave', ({ relatedTarget }) => {
    if (relatedTarget === null) document.body.classList.remove('dropping'); // it has left the window
});

addEventListener('drop', (event) => {
    document.body.classList.remove('dropping');
    if (!hasFiles(event.dataTransfer)) return;
    event.preventDefault();
    if (mayAdd) void uploadDropped(event.dataTransfer);
});

addEventListener('beforeunload', (event) => {
    if (isInProgress()) event.preventDefault(); // the browser asks whether to leave
});
