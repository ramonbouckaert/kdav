import { ask } from './dialog';
import { element } from './dom';
import { refresh } from './list';
import { endProgress, isInProgress, report, showProgress, startProgress } from './status';
import { createFolder, hasStatus, isFile, pathOf, put } from './webdav';

interface Item {
    /** The path from this folder. */
    names: string[];
    /** What to upload. It is an entry if it was in a folder that somebody dropped, or if it is that folder. */
    source: File | FileSystemEntry;
    /** Whether the folder that it goes to has just been created, so that nothing can be there yet. */
    isNew?: boolean;
}

const queue: Item[] = [];
/** Ends the present upload. What is chosen after that belongs to the next one, even if this one is not done yet. */
let cancelling = new AbortController();
/** What to do with every file that exists already, once somebody has decided that. */
let answerForAll = '';

function cancelUploads() {
    queue.length = 0;
    cancelling.abort();
    cancelling = new AbortController();
    answerForAll = '';
}

export const uploadFiles = (files: Iterable<File>) => upload([...files].map(fileItem));

const fileItem = (file: File): Item => ({ names: [file.name], source: file });

/** Must be called while the files are being dropped, because the browser forgets them afterwards. */
export function uploadDropped({ items }: DataTransfer): Promise<void> {
    return upload([...items].filter(({ kind }) => kind === 'file').map((item) => {
        const entry = item.webkitGetAsEntry();
        return entry?.isDirectory ? { names: [entry.name], source: entry } : fileItem(item.getAsFile()!);
    }));
}

async function upload(items: Item[]) {
    queue.push(...items);
    if (isInProgress() || queue.length === 0) return;
    answerForAll = '';
    startProgress(cancelUploads);
    for (let item = queue.shift(); item !== undefined; item = queue.shift()) {
        const { names, source, isNew = false } = item;
        const { signal } = cancelling;
        try {
            if (isFolder(source)) await uploadFolder(names, source, isNew, signal);
            else await uploadFile(names, source, isNew, signal);
        } catch (failure) {
            report(names.join('/'), failure);
            if (hasStatus(failure, 0, 401, 507)) queue.length = 0; // the others would fail too
        }
    }
    endProgress();
    await refresh();
}

const isFolder = (source: File | FileSystemEntry): source is FileSystemDirectoryEntry =>
    !(source instanceof File) && source.isDirectory;

/** Creates the folder, and puts what is in it at the front of the queue. */
async function uploadFolder(names: string[], folder: FileSystemDirectoryEntry, isNew: boolean, signal: AbortSignal) {
    showProgress(`Creating ${names.join('/')}`);
    const isCreated = await createFolder(`${pathOf(names)}/`);
    const entries = await entriesOf(folder);
    if (signal.aborted) return;
    queue.unshift(...entries.map((it) => ({ names: [...names, it.name], source: it, isNew: isNew || isCreated })));
}

async function entriesOf(folder: FileSystemDirectoryEntry): Promise<FileSystemEntry[]> {
    const reader = folder.createReader();
    const entries: FileSystemEntry[] = [];
    while (true) { // it returns only some at a time, and none at the end
        const some = await new Promise<FileSystemEntry[]>((resolve, reject) => reader.readEntries(resolve, reject));
        if (some.length === 0) return entries;
        entries.push(...some);
    }
}

async function uploadFile(names: string[], source: File | FileSystemEntry, isNew: boolean, signal: AbortSignal) {
    const name = names.join('/');
    const path = pathOf(names);
    showProgress(`Uploading ${name}`);
    const file = source instanceof File ? source : await fileOf(source as FileSystemFileEntry);
    // Fails if it cannot be read. To a request, that looks the same as a lost connection. In Chrome, a file that is
    // gone has the size 0, and so a part of it can be read.
    await (file.size > 0 ? file.slice(0, 1) : file).arrayBuffer();

    // Asked first, because browsers send the whole file before they look at what the server says.
    const headers: Record<string, string> = { 'X-OC-Mtime': `${file.lastModified / 1000}` };
    if (isNew || !await isFile(path)) headers['If-None-Match'] = '*';
    else if (!await mayReplace(name)) return;
    if (signal.aborted) return;
    await put(path, file, headers, signal, (sent, total) => {
        const others = queue.length > 0 ? `, and ${queue.length} more` : '';
        showProgress(`Uploading ${name}: ${Math.floor(100 * sent / (total || 1))} %${others}`, sent, total);
    });
}

const fileOf = (entry: FileSystemFileEntry) => new Promise<File>((resolve, reject) => entry.file(resolve, reject));

async function mayReplace(name: string): Promise<boolean> {
    if (answerForAll !== '') return answerForAll === 'Replace';
    const others = queue.length > 0;
    const forAll = element('input', { type: 'checkbox' });
    const answer = await ask(
        `There is already a file called “${name}”. Replace it?`,
        others ? ['Replace', 'Skip'] : ['Replace'],
        ...others ? [element('label', {}, forAll, 'Do the same for all others')] : [],
    );
    if (answer === '') cancelUploads();
    else if (forAll.checked) answerForAll = answer;
    return answer === 'Replace';
}
