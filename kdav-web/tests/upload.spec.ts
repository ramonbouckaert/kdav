import { chmod } from 'node:fs/promises';
import type { Folder } from './support/folder';
import type { FolderPage } from './support/folder-page';
import type { SlowServer } from './support/slow-server';
import { expect, test } from './support/test';

const file = (name: string, content = '') => ({ name, mimeType: 'text/plain', buffer: Buffer.from(content) });

/** More than what fits into the buffers of a connection, so that an upload can be stopped halfway. */
const BIG = 40 * 1024 * 1024;

/** Chooses a big file and a small one, and stops the upload in the middle of the first. */
async function stopHalfway(view: FolderPage, slowServer: SlowServer, disk: Folder) {
    await disk.write('big', Buffer.alloc(BIG));
    await disk.write('small');
    await view.open();
    slowServer.stopUploads();
    await view.picker.setInputFiles([disk.at('big'), disk.at('small')]);
    await expect(view.status.locator('p')).toHaveText(/%/);
}

test.describe('choosing files', () => {
    test('uploads them with their dates', async ({ view, folder, disk, page }) => {
        const dates = { 'a.txt': new Date('2001-02-03T04:05:06Z'), 'ü #1 100%?.txt': new Date('2026-01-01T00:00:00Z') };
        for (const [name, date] of Object.entries(dates)) await disk.write(name, `of ${name}`, date);
        await view.open();
        const chooser = page.waitForEvent('filechooser');
        await view.choose('Upload files');
        expect((await chooser).isMultiple()).toBe(true);
        await (await chooser).setFiles(Object.keys(dates).map(disk.at));
        await expect(view.names()).toHaveCount(2);
        await expect(view.status).toBeHidden();
        for (const [name, date] of Object.entries(dates)) {
            expect(await folder.read(name)).toBe(`of ${name}`);
            expect(await folder.modified(name)).toEqual(date);
        }
    });

    test('works with an empty file and one with any bytes', async ({ view, folder }) => {
        const bytes = Buffer.from(Array.from({ length: 256 }, (_, it) => it));
        await view.open();
        await view.picker.setInputFiles([file('empty'), { name: 'bytes', mimeType: '', buffer: bytes }]);
        await expect(view.names()).toHaveCount(2);
        expect(await folder.read('empty')).toBe('');
        expect(await folder.read('bytes')).toBe(bytes.toString('utf8'));
        await expect(view.size('bytes')).toHaveText('256 B');
    });

    test('works again with the same file', async ({ view, folder, disk }) => {
        await disk.write('a', 'one');
        await view.open();
        await view.picker.setInputFiles(disk.at('a'));
        await expect(view.names()).toHaveText(['a']);
        await disk.write('a', 'another');
        await view.picker.setInputFiles(disk.at('a'));
        await view.answer('Replace');
        await expect(view.size('a')).toHaveText('7 B');
        expect(await folder.read('a')).toBe('another');
    });
});

test.describe('a file that exists already', () => {
    test('is replaced only if somebody says so', async ({ view, folder }) => {
        await folder.write('a', 'old');
        await view.open();
        const requests = view.requests('PUT');
        await view.picker.setInputFiles(file('a', 'new'));
        await expect(view.dialog.locator('p')).toHaveText('There is already a file called “a”. Replace it?');
        // There is nothing to skip to.
        await expect(view.dialog.getByRole('button')).toHaveText(['Replace', 'Cancel']);
        await expect(view.dialog.getByRole('checkbox')).toHaveCount(0);
        await view.answer('Cancel');
        await expect(view.status).toBeHidden();
        expect(requests).toEqual([]);
        expect(await folder.read('a')).toBe('old');

        await view.picker.setInputFiles(file('a', 'new'));
        await view.answer('Replace');
        await expect(view.status).toBeHidden();
        expect(await folder.read('a')).toBe('new');
    });

    test('can be skipped', async ({ view, folder }) => {
        for (const name of ['a', 'b']) await folder.write(name, 'old');
        await view.open();
        await view.picker.setInputFiles(['a', 'b', 'c'].map((it) => file(it, 'new')));
        await expect(view.dialog).toContainText('“a”');
        await view.answer('Skip');
        await expect(view.dialog).toContainText('“b”');
        await view.answer('Replace');
        await expect(view.names()).toHaveCount(3);
        expect(await Promise.all(['a', 'b', 'c'].map(folder.read))).toEqual(['old', 'new', 'new']);
    });

    for (const [answer, content] of [['Replace', 'new'], ['Skip', 'old']]) {
        test(`can get the answer ${answer} together with all others`, async ({ view, folder }) => {
            const names = ['a', 'b', 'c'];
            for (const name of names) await folder.write(name, 'old');
            await view.open();
            const upload = () => view.picker.setInputFiles([...names, `after ${answer}`].map((it) => file(it, 'new')));
            await upload();
            await view.dialog.getByLabel('Do the same for all others').check();
            await view.answer(answer);
            await expect(view.names()).toHaveCount(4);
            await expect(view.status).toBeHidden();
            await expect(view.dialog).toHaveCount(0);
            expect(await Promise.all(names.map(folder.read))).toEqual(names.map(() => content));

            await upload(); // which is another decision
            await expect(view.dialog).toContainText('“a”');
            await view.answer('Cancel');
        });
    }

    test('needs an answer of its own if it is added later', async ({ view, folder }) => {
        const names = ['a', 'b', 'c', 'd'];
        for (const name of names) await folder.write(name, 'old');
        await view.open();
        const release = await view.hold('PUT');
        const requests = view.requests('PUT');
        await view.picker.setInputFiles([file('a', 'new'), file('b', 'new')]);
        await view.dialog.getByLabel('Do the same for all others').check();
        await view.answer('Replace');
        await expect.poll(() => requests.length).toBe(1);
        for (const name of ['c', 'd']) await view.picker.setInputFiles(file(name, 'new'));
        release();
        await expect(view.dialog).toContainText('“c”');
        await expect(view.dialog.getByRole('button')).toHaveText(['Replace', 'Skip', 'Cancel']);
        await expect(view.dialog.getByRole('checkbox')).toHaveCount(0); // nothing else was added together with it
        await view.answer('Skip');
        await expect(view.dialog).toContainText('“d”');
        await view.answer('Replace');
        await expect(view.status).toBeHidden();
        expect(await Promise.all(names.map(folder.read))).toEqual(['new', 'new', 'old', 'new']);
    });

    test('stops everything after it if somebody cancels', async ({ view, folder }) => {
        await folder.write('b', 'old');
        await view.open();
        await view.picker.setInputFiles(['a', 'b', 'c'].map((it) => file(it, 'new')));
        await view.answer('Cancel');
        await expect(view.names()).toHaveCount(2);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a', 'b']);
        expect(await folder.read('b')).toBe('old');
    });

    test('is not replaced if it is a folder', async ({ view, folder }) => {
        await folder.write('a/b');
        await view.open();
        await view.picker.setInputFiles([file('a'), file('c')]);
        await expect(view.failures).toHaveText(['a There is something with this name already.']);
        await expect(view.names()).toHaveText(['a/', 'c']);
        expect(await folder.content()).toEqual(['a/', 'a/b', 'c']);
    });

    test('is not replaced if it has only just appeared', async ({ view, folder }) => {
        await view.open();
        await view.intercept('PUT', async (route) => {
            await folder.write('a', 'of somebody else');
            await route.fallback();
        });
        await view.picker.setInputFiles(file('a', 'new'));
        await expect(view.failures).toHaveText(['a There is something with this name already.']);
        expect(await folder.read('a')).toBe('of somebody else');
    });
});

test.describe('an upload that takes long', () => {
    test('shows how far it is', async ({ slowView: view, slowServer, folder, disk }) => {
        await stopHalfway(view, slowServer, disk);
        await expect(view.status.locator('p')).toHaveText(/^Uploading big: \d+ %, and 1 more$/);
        const progress = view.status.getByRole('progressbar');
        await expect(progress).toBeVisible();
        const part = await progress.evaluate((it: HTMLProgressElement) => it.value / it.max);
        expect(part).toBeGreaterThan(0);
        expect(part).toBeLessThan(1);
        slowServer.resumeUploads();
        await expect(view.names()).toHaveCount(2);
        await expect(view.status).toBeHidden();
        expect((await folder.read('big')).length).toBe(BIG);
    });

    test('can be cancelled, and leaves nothing', async ({ slowView: view, slowServer, folder, disk }) => {
        await stopHalfway(view, slowServer, disk);
        await view.button('Cancel').click();
        await expect(view.status).toBeHidden();
        slowServer.resumeUploads();
        await expect.poll(folder.content).toEqual([]);
        await view.picker.setInputFiles(disk.at('small')); // and the next upload works
        await expect(view.names()).toHaveText(['small']);
    });

    test('can be cancelled before the server answers, and the next one still works', async ({ view, folder }) => {
        await view.open();
        const release = await view.hold('HEAD');
        const requests = view.requests('HEAD');
        await view.picker.setInputFiles(file('a'));
        await expect.poll(() => requests.length).toBe(1);
        await view.button('Cancel').click();
        await view.picker.setInputFiles(file('b'));
        release();
        await expect(view.names()).toHaveText(['b']);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['b']);
    });

    test('is one with what is added to it', async ({ view, folder }) => {
        await view.open();
        const release = await view.hold('PUT');
        const requests = view.requests('PUT');
        await view.picker.setInputFiles(file('a'));
        await expect.poll(() => requests.length).toBe(1);
        await view.picker.setInputFiles([file('b'), file('c')]);
        await view.page.waitForTimeout(300);
        expect(requests).toHaveLength(1);
        release();
        await expect(view.names()).toHaveCount(3);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a', 'b', 'c']);
    });

    test('does not load the list again and again', async ({ view, folder }) => {
        await view.open();
        const release = await view.hold('PUT');
        const uploads = view.requests('PUT');
        await view.picker.setInputFiles(file('a'));
        await expect.poll(() => uploads.length).toBe(1);
        const requests = view.requests('GET');
        await folder.write('b');
        await view.page.waitForTimeout(1000);
        expect(requests).toEqual([]);
        release();
        await expect(view.names()).toHaveCount(2);
    });

    test('is not lost if somebody leaves by accident', async ({ view, folder, page }) => {
        await view.open();
        const release = await view.hold('PUT');
        const uploads = view.requests('PUT');
        await view.choose('New folder'); // browsers only ask if somebody has used the page
        await view.answer('Cancel');
        await view.picker.setInputFiles(file('a', 'content'));
        await expect.poll(() => uploads.length).toBe(1);
        const question = page.waitForEvent('dialog');
        await page.close({ runBeforeUnload: true });
        expect((await question).type()).toBe('beforeunload');
        await (await question).dismiss();
        release();
        await expect(view.names()).toHaveText(['a']);
        expect(await folder.read('a')).toBe('content');

        const isClosed = page.waitForEvent('close'); // without a question
        await page.close({ runBeforeUnload: true });
        await isClosed;
    });
});

test.describe('if an upload fails', () => {
    test('the others go on', async ({ view, folder }) => {
        await view.open();
        await view.intercept('PUT', (route) =>
            route.request().url().endsWith('/a') ? route.fulfill({ status: 403 }) : route.fallback());
        await view.picker.setInputFiles(['a', 'b'].map((it) => file(it)));
        await expect(view.failures).toHaveText(['a You are not allowed to do this.']);
        await expect(view.names()).toHaveText(['b']);
        await expect(view.button('Close')).toBeVisible();
        expect(await folder.content()).toEqual(['b']);
    });

    const reasons = { 401: 'You are not logged in any more.', 507: 'There is not enough space.' };
    for (const [status, reason] of Object.entries(reasons)) {
        test(`with the status ${status}, the others are not tried`, async ({ view }) => {
            await view.open();
            await view.intercept('PUT', (route) => route.fulfill({ status: Number(status) }));
            const requests = view.requests('PUT');
            await view.picker.setInputFiles(['a', 'b', 'c'].map((it) => file(it)));
            await expect(view.failures).toHaveText([`a ${reason}`]);
            await expect(view.button('Close')).toBeVisible();
            expect(requests).toHaveLength(1);
        });
    }

    test('without a connection, the others are not tried', async ({ slowView: view, slowServer, disk }) => {
        await stopHalfway(view, slowServer, disk);
        slowServer.close();
        await expect(view.failures).toHaveText([
            'big The connection to the server was lost.',
            'This folder The connection to the server was lost.',
        ]);
    });

    test('because the file cannot be read, that is the reason', async ({ view, folder, disk }) => {
        for (const name of ['a', 'b']) await disk.write(name, name);
        await chmod(disk.at('a'), 0);
        await view.open();
        await view.picker.setInputFiles(['a', 'b'].map(disk.at));
        await expect(view.failures).toHaveText(['a It cannot be read.']);
        await expect(view.names()).toHaveText(['b']);
        expect(await folder.content()).toEqual(['b']);
    });

    test('because the file is gone, that is the reason', async ({ view, folder, disk }) => {
        for (const name of ['a', 'b', 'c']) await disk.write(name, name);
        await view.open();
        const release = await view.hold('PUT');
        await view.picker.setInputFiles(['a', 'b', 'c'].map(disk.at));
        await expect(view.status).toContainText('Uploading a');
        await disk.delete('b');
        release();
        await expect(view.failures).toHaveText(['b It cannot be read.']);
        await expect(view.names()).toHaveCount(2);
        expect(await folder.content()).toEqual(['a', 'c']);
    });
});
