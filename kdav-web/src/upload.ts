import { ask } from './dialog';
import { element } from './dom';
import { refresh } from './list';
import { endProgress, isInProgress, report, showProgress, startProgress } from './status';
import { createFolder, hasStatus, isFile, pathOf, put } from './webdav';

/** Files and folders that somebody has chosen or dropped together. */
interface Batch {
    /** What to do with every file in it that exists already, once somebody has decided that. */
    answerForAll?: string;
}

interface Item {
    /** The path from this folder. */
    names: string[];
    /** What to upload. It is an entry if it was in a folder that somebody dropped, or if it is that folder. */
    source: File | FileSystemEntry;
    /** Whether the folder that it goes to has just been created, so that nothing can be there yet. */
    isNew?: boolean;
    batch: Batch;
}

const queue: Item[] = [];
/** Ends the present upload. What is chosen after that belongs to the next one, even if this one is not done yet. */
let cancelling = new AbortController();

function cancelUploads() {
    queue.length = 0;
    cancelling.abort();
    cancelling = new AbortController();
}

export const uploadFiles = (files: Iterable<File>) => upload([...files].map(fileItem));

const fileItem = (file: File) => ({ names: [file.name], source: file });

/** Must be called while the files are being dropped, because the browser forgets them afterwards. */
export function uploadDropped({ items }: DataTransfer): Promise<void> {
    return upload([...items].filter(({ kind }) => kind === 'file').map((item) => {
        const entry = item.webkitGetAsEntry();
        return entry?.isDirectory ? { names: [entry.name], source: entry } : fileItem(item.getAsFile()!);
    }));
}

async function upload(items: Omit<Item, 'batch'>[]) {
    const batch = {};
    queue.push(...items.map((it) => ({ ...it, batch })));
    if (isInProgress() || queue.length === 0) return;
    startProgress(cancelUploads);
    for (let item = queue.shift(); item !== undefined; item = queue.shift()) {
        const { names, source } = item;
        const { signal } = cancelling;
        try {
            if (isFolder(source)) await uploadFolder(item, source, signal);
            else await uploadFile(item, signal);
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
async function uploadFolder({ names, isNew, batch }: Item, folder: FileSystemDirectoryEntry, signal: AbortSignal) {
    showProgress(`Creating ${names.join('/')}`);
    const isCreated = await createFolder(`${pathOf(names)}/`);
    const entries = await entriesOf(folder);
    if (signal.aborted) return;
    queue.unshift(...entries.map((it) => (
        { names: [...names, it.name], source: it, isNew: isNew || isCreated, batch }
    )));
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

async function uploadFile({ names, source, isNew, batch }: Item, signal: AbortSignal) {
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
    else if (!await mayReplace(name, batch)) return;
    if (signal.aborted) return;
    await put(path, file, headers, signal, (sent, total) => {
        const others = queue.length > 0 ? `, and ${queue.length} more` : '';
        showProgress(`Uploading ${name}: ${Math.floor(100 * sent / (total || 1))} %${others}`, sent, total);
    });
}

const fileOf = (entry: FileSystemFileEntry) => new Promise<File>((resolve, reject) => entry.file(resolve, reject));

async function mayReplace(name: string, batch: Batch): Promise<boolean> {
    if (batch.answerForAll !== undefined) return batch.answerForAll === 'Replace';
    // What was added later is not one of the others, because nobody could have meant that.
    const hasOthers = queue.some((it) => it.batch === batch);
    const forAll = element('input', { type: 'checkbox' });
    const answer = await ask(
        `There is already a file called “${name}”. Replace it?`,
        queue.length > 0 ? ['Replace', 'Skip'] : ['Replace'],
        ...hasOthers ? [element('label', {}, forAll, 'Do the same for all others')] : [],
    );
    if (answer === '') cancelUploads();
    else if (forAll.checked) batch.answerForAll = answer;
    return answer === 'Replace';
}
