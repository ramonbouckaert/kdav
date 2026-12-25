/* What the buttons do, apart from uploads. */

import { ask, askName } from './dialog';
import { refresh } from './list';
import { closeStatus, isInProgress, report } from './status';
import { pathOf, send } from './webdav';

/** Makes one change to what has this [name], and shows the folder as it is then. */
async function change(name: string, ...request: Parameters<typeof send>) {
    if (!isInProgress()) closeStatus();
    try {
        await send(...request);
    } catch (failure) {
        report(name, failure);
    }
    await refresh();
}

export async function addFolder() {
    const name = await askName('Name of the new folder:', 'Create');
    if (name !== '') await change(name, 'MKCOL', `${pathOf([name])}/`);
}

export async function rename({ title, pathname }: HTMLAnchorElement) {
    const name = await askName(`New name for “${title}”:`, 'Rename', title);
    if (name === '' || name === title) return;
    const destination = pathOf([name]) + (pathname.endsWith('/') ? '/' : '');
    await change(title, 'MOVE', pathname, { Destination: destination, Overwrite: 'F' });
}

export async function remove({ title, pathname }: HTMLAnchorElement) {
    const what = pathname.endsWith('/') ? `the folder “${title}” with everything in it` : `“${title}”`;
    if (await ask(`Delete ${what}?`, ['Delete']) !== '') await change(title, 'DELETE', pathname);
}
