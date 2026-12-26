/* What the menu does, apart from uploads. */

import { ask, askName } from './dialog';
import { element } from './dom';
import { refresh } from './list';
import { closeStatus, isInProgress, report } from './status';
import { hasStatus, isFolder, nameOf, pathOf, send, siblingOf, urlOf } from './webdav';

/** Sends a request for what has this [name], and says whether that worked. If it did not, people see why. */
async function attempt(name: string, ...request: Parameters<typeof send>): Promise<boolean> {
    if (!isInProgress()) closeStatus();
    try {
        await send(...request);
        return true;
    } catch (failure) {
        report(name, failure);
        return false;
    }
}

/** Makes one change to what has this [name], and shows the folder as it is then. */
async function change(name: string, ...request: Parameters<typeof send>) {
    await attempt(name, ...request);
    await refresh();
}

/** Has the browser save a file. It is asked for first, because browsers hardly say why a download fails. */
export async function download(link: HTMLAnchorElement) {
    const { pathname } = link;
    const name = nameOf(link);
    if (await attempt(name, 'HEAD', pathname)) element('a', { href: urlOf(pathname), download: name }).click();
}

export async function addFolder() {
    const name = await askName('Name of the new folder:', 'Create');
    if (name !== '') await change(name, 'MKCOL', `${pathOf([name])}/`);
}

export async function rename(link: HTMLAnchorElement) {
    const { pathname } = link;
    const oldName = nameOf(link);
    const name = await askName(`New name for “${oldName}”:`, 'Rename', oldName);
    if (name === '' || name === oldName) return;
    await change(oldName, 'MOVE', pathname, { Destination: siblingOf(pathname, name), Overwrite: 'F' });
}

/** Deletes everything that these links lead to, one after the other. */
export async function remove(links: HTMLAnchorElement[]) {
    const name = nameOf(links[0]);
    const what = links.length > 1
        ? `these ${links.length} items${links.some(isFolder) ? ', and everything in the folders' : ''}`
        : isFolder(links[0]) ? `the folder “${name}” with everything in it` : `“${name}”`;
    if (await ask(`Delete ${what}?`, ['Delete']) === '') return;
    if (!isInProgress()) closeStatus();
    // The results of a search can have a folder and also something in it, which is gone together with that.
    const folders = links.filter(isFolder).map(({ pathname }) => pathname);
    const isInFolder = ({ pathname }: HTMLAnchorElement) =>
        folders.some((it) => pathname !== it && pathname.startsWith(it));
    for (const link of links.filter((it) => !isInFolder(it))) {
        try {
            await send('DELETE', link.pathname);
        } catch (failure) {
            report(nameOf(link), failure);
            if (hasStatus(failure, 0, 401)) break; // the others would fail too
        }
    }
    await refresh();
}
