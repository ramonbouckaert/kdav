import { chmod } from 'node:fs/promises';
import { expect, test } from './support/test';

test('dropped files are uploaded', async ({ view, folder }) => {
    await view.open();
    await view.dropFiles({ a: 'of a', b: 'of b' });
    await expect(view.names()).toHaveCount(2);
    await expect(view.status).toBeHidden();
    expect(await Promise.all(['a', 'b'].map(folder.read))).toEqual(['of a', 'of b']);
});

test('the page shows where to drop files', async ({ view, page }) => {
    await view.open();
    const body = page.locator('body');
    const text = () => body.evaluate((it) => getComputedStyle(it, '::after').content);
    const drag = (type: string, isOver: boolean) => page.evaluate(([type, isOver]) => {
        const dataTransfer = new DataTransfer();
        dataTransfer.items.add(new File([], 'a'));
        const relatedTarget = isOver ? document.querySelector('h1') : null;
        const event = new DragEvent(type, { dataTransfer, relatedTarget, bubbles: true, cancelable: true });
        document.body.dispatchEvent(event);
    }, [type, isOver] as const);

    expect(await text()).toBe('none');
    await drag('dragover', true);
    expect(await text()).toBe('"Drop here to upload to this folder"');
    await drag('dragleave', true); // from one element of the page to another
    await expect(body).toHaveClass('dropping');
    await drag('dragleave', false);
    await expect(body).not.toHaveClass('dropping');
    await drag('dragover', true);
    await drag('drop', true);
    await expect(body).not.toHaveClass('dropping');
    await expect(view.names()).toHaveText(['a']);
});

test('dragging something else is left to the browser', async ({ view, page }) => {
    await view.open();
    const requests = view.requests();
    expect(await view.drop('text')).toEqual([true, true]);
    await expect(page.locator('body')).not.toHaveClass('dropping');
    expect(requests).toEqual([]);
});

test.describe('dropped folders', () => {
    test.skip(({ browserName }) => browserName !== 'chromium', 'Only Chromium lets a test drop a folder.');

    test('are uploaded with everything in them', async ({ view, folder, disk }) => {
        const date = new Date('2001-02-03T04:05:06Z');
        await disk.write('a #1/b %/c ü', 'content', date);
        await disk.create('a #1/empty');
        await disk.write('file', 'of file');
        await view.open();
        const checks = view.requests('HEAD');
        await view.dropFromDisk(disk.at('a #1'), disk.at('file'));
        await expect(view.names()).toHaveText(['a #1/', 'file']);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a #1/', 'a #1/b %/', 'a #1/b %/c ü', 'a #1/empty/', 'file']);
        expect(await folder.read('a #1/b %/c ü')).toBe('content');
        expect(await folder.modified('a #1/b %/c ü')).toEqual(date);
        // Nothing can be in a folder that is new.
        expect(checks.map((it) => new URL(it.url()).pathname.split('/').at(-1))).toEqual(['file']);
    });

    test('can have more files than browsers list at once', async ({ view, folder, disk }) => {
        const names = Array.from({ length: 120 }, (_, it) => `a/${it}`); // Chrome lists 100
        for (const name of names) await disk.write(name);
        await view.open();
        await view.dropFromDisk(disk.at('a'));
        await expect(view.names()).toHaveText(['a/'], { timeout: 15_000 }); // at the end
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a/', ...names].sort());
    });

    test('are added to those that exist', async ({ view, folder, disk }) => {
        await folder.write('a/old', 'old');
        await folder.write('a/both', 'old');
        for (const name of ['a/both', 'a/new', 'a/b/new']) await disk.write(name, 'new');
        await view.open();
        await view.dropFromDisk(disk.at('a'));
        await expect(view.dialog).toContainText('There is already a file called “a/both”. Replace it?');
        await view.answer('Replace');
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a/', 'a/b/', 'a/b/new', 'a/both', 'a/new', 'a/old']);
        expect(await Promise.all(['a/old', 'a/both'].map(folder.read))).toEqual(['old', 'new']);
    });

    test('do not replace a file, whether there is something in them or not', async ({ view, folder, disk }) => {
        for (const name of ['empty', 'full']) await folder.write(name, 'file');
        await disk.create('empty');
        await disk.write('full/a/b');
        await disk.write('other');
        await view.open();
        const uploads = view.requests('PUT');
        await view.dropFromDisk(...['empty', 'full', 'other'].map(disk.at));
        await expect(view.names()).toHaveCount(3);
        await expect(view.failures).toHaveText([
            'empty There is something with this name already.',
            'full There is something with this name already.',
        ]);
        expect(uploads).toHaveLength(1); // nothing that is in the folder, because that would fail too
        expect(await folder.content()).toEqual(['empty', 'full', 'other']);
    });

    test('need only one answer for all files in them', async ({ view, folder, disk }) => {
        const names = ['d/a', 'd/b/c', 'e'];
        for (const name of names) {
            await folder.write(name, 'old');
            await disk.write(name, 'new');
        }
        await view.open();
        await view.dropFromDisk(disk.at('d'), disk.at('e'));
        await view.dialog.getByLabel('Do the same for all others').check();
        await view.answer('Replace');
        await expect(view.status).toBeHidden();
        expect(await Promise.all(names.map(folder.read))).toEqual(names.map(() => 'new'));
    });

    test('are added to those that nobody can look into', async ({ view, folder, disk }) => {
        await folder.create('a');
        await chmod(folder.at('a'), 0o333);
        await disk.write('a/b', 'content');
        await view.open();
        const uploads = view.requests('PUT');
        await view.dropFromDisk(disk.at('a'));
        await expect.poll(() => uploads.length).toBe(1);
        await expect(view.status).toBeHidden();
        await chmod(folder.at('a'), 0o755);
        expect(await folder.read('a/b')).toBe('content');
    });

    test('can be cancelled before what is in them', async ({ view, folder, disk }) => {
        for (const name of ['a/1', 'a/2', 'a/b/3']) await disk.write(name);
        await view.open();
        const release = await view.hold('MKCOL');
        const uploads = view.requests('PUT');
        await view.dropFromDisk(disk.at('a'));
        await expect(view.status).toContainText('Creating a');
        await view.button('Cancel').click();
        release();
        await expect(view.names()).toHaveText(['a/']);
        await expect(view.status).toBeHidden();
        expect(uploads).toEqual([]);
        expect(await folder.content()).toEqual(['a/']);
    });

    test('are skipped if they cannot be created', async ({ view, folder, disk }) => {
        await disk.write('a/b/c');
        await disk.write('a/d');
        await view.open();
        await view.intercept('MKCOL', (route) =>
            route.request().url().endsWith('/b/') ? route.fulfill({ status: 403 }) : route.fallback());
        await view.dropFromDisk(disk.at('a'));
        await expect(view.failures).toHaveText(['a/b You are not allowed to do this.']);
        await expect(view.button('Close')).toBeVisible();
        expect(await folder.content()).toEqual(['a/', 'a/d']);
    });
});
