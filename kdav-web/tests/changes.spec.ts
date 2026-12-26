import { expect, test } from './support/test';

/** Names with characters that mean something in URLs, HTML or CSS, or that are outside ASCII. */
const awkward = ['a b', '100%', '%41', 'a#b?c=d&e', '<b>"it\'s"&amp;', 'ünï 日本 🎉', '+;,:@=$', '\\'];

test.describe('a new folder', () => {
    test('appears in the list', async ({ view, folder }) => {
        await view.open();
        await view.addFolder('new');
        await expect(view.names()).toHaveText(['new/']);
        await expect(view.dialog).toHaveCount(0);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['new/']);
    });

    test('is created with the Enter key', async ({ view, folder, page }) => {
        await view.open();
        await view.button('New folder').click();
        await expect(view.dialog).toContainText('Name of the new folder:');
        await expect(view.dialog.getByRole('textbox')).toBeFocused();
        await page.keyboard.type('new');
        await page.keyboard.press('Enter');
        await expect(view.names()).toHaveText(['new/']);
        expect(await folder.content()).toEqual(['new/']);
    });

    test('can have any name', async ({ view, folder }) => {
        await view.open();
        for (const name of awkward) {
            await view.addFolder(name);
            await expect(view.row(name)).toHaveCount(1);
        }
        expect(await folder.content()).toEqual(awkward.map((it) => `${it}/`).sort());
    });

    test('needs a name', async ({ view, page }) => {
        await view.open();
        const requests = view.requests('MKCOL');
        await view.button('New folder').click();
        await view.answer('Cancel'); // which needs none
        await expect(view.dialog).toHaveCount(0);
        for (const create of [() => view.answer('Create'), () => page.keyboard.press('Enter')]) {
            await view.button('New folder').click();
            await create();
            await expect(view.dialog.getByRole('textbox')).toBeFocused();
            await view.answer('Cancel'); // which Firefox would cover with what it says about the name
            await expect(view.dialog).toHaveCount(0);
        }
        expect(requests).toEqual([]);
    });

    test('is not created if somebody cancels', async ({ view, folder, page }) => {
        await view.open();
        const requests = view.requests();
        for (const cancel of [() => view.answer('Cancel'), () => page.keyboard.press('Escape')]) {
            await view.button('New folder').click();
            await view.dialog.getByRole('textbox').fill('new');
            await cancel();
            await expect(view.dialog).toHaveCount(0);
        }
        expect(requests).toEqual([]);
        expect(await folder.content()).toEqual([]);
    });
});

test.describe('renaming', () => {
    test('changes the name of a file', async ({ view, folder }) => {
        await folder.write('old.txt', 'content');
        await view.open();
        await view.rename('old.txt', 'new.txt');
        await expect(view.names()).toHaveText(['new.txt']);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['new.txt']);
        expect(await folder.read('new.txt')).toBe('content');
    });

    test('changes the name of a folder with what is in it', async ({ view, folder }) => {
        await folder.write('old/a/b', 'content');
        await view.open('?C=N&O=A'); // which is in the URLs of folders too
        await view.rename('old', 'new');
        await expect(view.names()).toHaveText(['new/']);
        expect(await folder.content()).toEqual(['new/', 'new/a/', 'new/a/b']);
    });

    test('works from and to any name', async ({ view, folder }) => {
        await folder.write(awkward[0]);
        await view.open();
        for (const [index, name] of awkward.slice(1).entries()) {
            await view.rename(awkward[index], name);
            await expect(view.names()).toHaveText([name]);
            expect(await folder.content()).toEqual([name]);
        }
    });

    test('starts with the old name, and selects it without the extension', async ({ view, folder }) => {
        const selected = { 'a.tar.gz': 'a.tar', 'no extension': 'no extension', '.hidden': '.hidden', 'a.b': 'a' };
        for (const name of Object.keys(selected)) await folder.write(name);
        await view.open();
        for (const [name, part] of Object.entries(selected)) {
            await view.button(`Rename ${name}`).click();
            await expect(view.dialog).toContainText(`New name for “${name}”:`);
            const input = view.dialog.getByRole('textbox');
            await expect(input).toBeFocused();
            await expect(input).toHaveValue(name);
            expect(await input.evaluate((it: HTMLInputElement) =>
                it.value.slice(it.selectionStart!, it.selectionEnd!))).toBe(part);
            await view.answer('Cancel');
        }
    });

    test('does nothing with the same name, or if somebody cancels', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        const requests = view.requests();
        await view.rename('a', 'a');
        await expect(view.dialog).toHaveCount(0);
        await view.button('Rename a').click();
        await view.dialog.getByRole('textbox').fill('b');
        await view.answer('Cancel');
        await expect(view.dialog).toHaveCount(0);
        expect(requests).toEqual([]);
        expect(await folder.content()).toEqual(['a']);
    });

    test('never replaces anything', async ({ view, folder }) => {
        await folder.write('a', 'of a');
        await folder.write('b', 'of b');
        await folder.write('folder/c');
        await view.open();
        for (const name of ['b', 'folder']) {
            await view.rename('a', name);
            await expect(view.failures).toHaveText(['a There is something with this name already.']);
            await view.button('Close').click();
        }
        expect(await folder.content()).toEqual(['a', 'b', 'folder/', 'folder/c']);
        expect(await folder.read('b')).toBe('of b');
    });
});

test.describe('deleting', () => {
    test('removes a file', async ({ view, folder }) => {
        await folder.write('a');
        await folder.write('b');
        await view.open();
        await view.button('Delete a').click();
        await expect(view.dialog.locator('p')).toHaveText('Delete “a”?');
        await view.answer('Delete');
        await expect(view.names()).toHaveText(['b']);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['b']);
    });

    test('removes a folder with everything in it', async ({ view, folder }) => {
        await folder.write('a/b/c');
        await view.open();
        await view.button('Delete a').click();
        await expect(view.dialog.locator('p')).toHaveText('Delete the folder “a” with everything in it?');
        await view.answer('Delete');
        await expect(view.names()).toHaveCount(0);
        expect(await folder.content()).toEqual([]);
    });

    test('works with any name', async ({ view, folder }) => {
        for (const name of awkward) await folder.write(name);
        await view.open();
        for (const [index, name] of awkward.entries()) {
            await view.remove(name);
            await expect(view.names()).toHaveCount(awkward.length - index - 1);
            await expect(view.row(name)).toHaveCount(0);
        }
        expect(await folder.content()).toEqual([]);
    });

    test('does nothing if somebody cancels, as the Enter key does', async ({ view, folder, page }) => {
        await folder.write('a');
        await view.open();
        const requests = view.requests();
        for (const cancel of [
            () => view.answer('Cancel'),
            () => page.keyboard.press('Escape'),
            () => page.keyboard.press('Enter'), // so that nobody deletes something by accident
        ]) {
            await view.button('Delete a').click();
            await expect(view.dialog.getByRole('button', { name: 'Cancel' })).toBeFocused();
            await cancel();
            await expect(view.dialog).toHaveCount(0);
        }
        expect(requests).toEqual([]);
        expect(await folder.content()).toEqual(['a']);
    });
});
