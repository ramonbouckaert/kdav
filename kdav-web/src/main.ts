/*
 * Lets people change the folder that the page shows. Everything here is a WebDAV request for the folder or for
 * something in it. The page also works without this script, but then only to look around.
 */

import { addFolder, remove, rename } from './changes';
import { element } from './dom';
import { completeList, mayAdd, mayRemove, type RowAction } from './list';
import { followChanges } from './live';
import { isInProgress, statusBox } from './status';
import { uploadDropped, uploadFiles } from './upload';

function tools(): HTMLElement {
    const picker = element('input', {
        type: 'file',
        multiple: true,
        hidden: true,
        onchange: () => {
            void uploadFiles(picker.files!);
            picker.value = ''; // so that the same file can be chosen again
        },
    });
    return element(
        'span',
        { id: 'tools' },
        picker,
        element('button', { type: 'button', textContent: 'Upload files', onclick: () => picker.click() }),
        element('button', { type: 'button', textContent: 'New folder', onclick: () => void addFolder() }),
    );
}

/** Renaming removes the old name and adds the new one, so it needs both. */
function rowActions(): RowAction[] {
    if (!mayRemove) return [];
    const removal = { symbol: '✕', name: 'Delete', run: remove };
    return mayAdd ? [{ symbol: '✎', name: 'Rename', run: rename }, removal] : [removal];
}

document.body.append(statusBox);
if (mayAdd) document.querySelector('h1')!.append(tools());
completeList(rowActions());
followChanges();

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
