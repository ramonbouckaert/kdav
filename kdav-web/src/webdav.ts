/* Requests for the folder that the page shows, and for what is in it. */

/** The path of the folder, with a slash at the end. */
const folder = location.pathname.replace(/\/*$/, '/');

const TAKEN = 'There is something with this name already.';
const reasons: Record<number, string> = {
    0: 'The connection to the server was lost.',
    207: 'Only a part of it could be changed.',
    400: 'The server does not accept this name.',
    401: 'You are not logged in any more.',
    403: 'You are not allowed to do this.',
    404: 'It is not there any more.',
    405: TAKEN,
    409: 'The folder that it belongs in is not there any more.',
    412: TAKEN,
    414: 'The name is too long.',
    423: 'Somebody has locked it.',
    507: 'There is not enough space.',
};

/** What the server did not do. The status is 0 if there was no answer. */
export class Failure extends Error {
    readonly status: number;

    constructor(status: number) {
        super(reasons[status] ?? `The server answered with the status ${status}.`);
        this.status = status;
    }
}

export const hasStatus = (failure: unknown, ...statuses: number[]) =>
    failure instanceof Failure && statuses.includes(failure.status);

/** The path of something in the folder, or in a folder in it. */
export const pathOf = (names: string[]) => folder + names.map(encodeURIComponent).join('/');

/** The names in a path, from the outermost folder to what it leads to. */
export const decodedNames = (path: string) => path.split('/').filter((it) => it !== '').map(decodeURIComponent);

/** The name of what a link in the list leads to. */
export const nameOf = ({ pathname }: HTMLAnchorElement) => decodedNames(pathname).at(-1)!;

export const isFolder = ({ pathname }: HTMLAnchorElement) => pathname.endsWith('/');

/** The path of something with another name in the same folder as this [path], which is not always that of the page. */
export const siblingOf = (path: string, name: string) =>
    path.replace(/[^/]*\/?$/, '') + encodeURIComponent(name) + (path.endsWith('/') ? '/' : '');

/** Without a username and password from the address, which requests must not have in their URL. */
export const urlOf = (path: string) => location.origin + path;

export async function send(
    method: string,
    path: string,
    headers: Record<string, string> = {},
    more: Pick<RequestInit, 'body' | 'signal'> = {},
): Promise<Response> {
    let response: Response;
    try {
        response = await fetch(urlOf(path), { ...more, method, headers, cache: 'no-store' });
    } catch {
        throw new Failure(0);
    }
    if (response.status === 304) return response; // only if the headers ask for it
    // As the answer to a change, 207 means that a part of it has failed.
    if (!response.ok || (response.status === 207 && method !== 'SEARCH')) throw new Failure(response.status);
    return response;
}

/** Whether there is a file. If there is a folder, that is a failure, because no file can replace it. */
export async function isFile(path: string): Promise<boolean> {
    let response: Response;
    try {
        response = await send('HEAD', path);
    } catch (failure) {
        if (hasStatus(failure, 404)) return false;
        throw failure;
    }
    if (response.headers.get('Content-Location')?.endsWith('/')) throw new Failure(405);
    return true;
}

/** Creates a folder unless it exists already, and says whether it did. If there is a file, that is a failure. */
export async function createFolder(path: string): Promise<boolean> {
    try {
        await send('MKCOL', path);
        return true;
    } catch (failure) {
        if (hasStatus(failure, 405) && await isFolderAt(path)) return false;
        throw failure;
    }
}

/** Whether there is a folder at this [path], which ends with a slash. With that, kdav does not find a file. */
async function isFolderAt(path: string): Promise<boolean> {
    try {
        await send('HEAD', path);
        return true;
    } catch (failure) {
        if (hasStatus(failure, 404)) return false;
        if (hasStatus(failure, 403)) return true; // people can add files even to a folder that they cannot read
        throw failure;
    }
}

/** Uploads a file, unless [signal] stops that. Not with `fetch`, which does not say how much it has sent. */
export function put(
    path: string,
    content: Blob,
    headers: Record<string, string>,
    signal: AbortSignal,
    onProgress: (sent: number, total: number) => void,
): Promise<void> {
    return new Promise((resolve, reject) => {
        const request = new XMLHttpRequest();
        const abort = () => request.abort();
        signal.addEventListener('abort', abort);
        request.open('PUT', urlOf(path));
        for (const [name, value] of Object.entries(headers)) request.setRequestHeader(name, value);
        request.upload.onprogress = ({ loaded, total }) => onProgress(loaded, total);
        request.onload = () => request.status < 300 ? resolve() : reject(new Failure(request.status));
        request.onerror = () => reject(new Failure(0));
        request.onabort = () => resolve();
        request.onloadend = () => signal.removeEventListener('abort', abort);
        request.send(content);
    });
}
