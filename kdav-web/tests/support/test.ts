import { test as base } from '@playwright/test';
import { mkdir, mkdtemp, rm } from 'node:fs/promises';
import { basename, join } from 'node:path';
import { Folder } from './folder';
import { FolderPage } from './folder-page';
import { SlowServer } from './slow-server';

export { expect } from '@playwright/test';

interface Fixtures {
    /** An empty folder for this test. Its name has characters that mean something in URLs. */
    folder: Folder;
    /** An empty directory that kdav does not serve, with what people have on their own computer. */
    disk: Folder;
    /** The page of [folder] from the server without users. It is not open yet. */
    view: FolderPage;
    slowServer: SlowServer;
    /** The same page, but through [slowServer]. */
    slowView: FolderPage;
}

/** The URL of the page for [folder] at a [server]. */
export const urlOf = (server: string, folder: Folder) => `${server}/${encodeURIComponent(basename(folder.path))}/`;

export const test = base.extend<Fixtures>({
    // Needs the folder first, so that the pages are closed before it is deleted. They would notice that, and make
    // requests while the test ends.
    context: async ({ folder: _, context }, use) => use(context),
    // A script that fails can leave a page that looks right, so no test may cause an error that nothing handles.
    page: async ({ page }, use) => {
        const errors: Error[] = [];
        page.on('pageerror', (it) => errors.push(it));
        await use(page);
        if (errors.length > 0) throw new AggregateError(errors, `The script has failed: ${errors.join(', ')}`);
    },
    folder: async ({}, use) => {
        const path = await mkdtemp(join(process.env.KDAV_ROOT!, '50% of ü #1? & '));
        const folder = new Folder(path);
        await use(folder);
        await folder.chmod(0o755).catch(() => {}); // some tests delete it, or make it read-only
        await rm(path, { recursive: true, force: true });
    },
    disk: async ({}, use, testInfo) => {
        const path = testInfo.outputPath('disk');
        await mkdir(path, { recursive: true });
        await use(new Folder(path));
        await rm(path, { recursive: true });
    },
    view: async ({ page, folder }, use) => {
        await use(new FolderPage(page, urlOf(process.env.KDAV_OPEN!, folder)));
    },
    slowServer: async ({}, use) => {
        const server = await SlowServer.start(process.env.KDAV_OPEN!);
        await use(server);
        server.close();
    },
    slowView: async ({ page, folder, slowServer }, use) => {
        await use(new FolderPage(page, urlOf(slowServer.url, folder)));
    },
});
