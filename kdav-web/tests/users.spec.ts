import { FolderPage } from './support/folder-page';
import { PASSWORD } from './support/servers';
import { expect, test as base, urlOf } from './support/test';

/** With the page that [user] sees after logging in. */
const test = base.extend<{ user: string }>({
    user: ['alice', { option: true }],
    httpCredentials: async ({ user }, use) => use({ username: user, password: PASSWORD }),
    view: async ({ page, folder }, use) => use(new FolderPage(page, urlOf(process.env.KDAV_WITH_USERS!, folder))),
});

test('somebody who has logged in can do everything', async ({ view, folder }) => {
    await view.open();
    await view.addFolder('a');
    await expect(view.names()).toHaveText(['a/']);
    await view.rename('a', 'b');
    await expect(view.names()).toHaveText(['b/']);
    await view.remove('b');
    await expect(view.names()).toHaveCount(0);
    await view.picker.setInputFiles({ name: 'c', mimeType: '', buffer: Buffer.from('content') });
    await expect(view.names()).toHaveText(['c']);
    expect(await folder.read('c')).toBe('content');
    await folder.write('d');
    await expect(view.names()).toHaveCount(2);
    await expect(view.status).toBeHidden();
});

test.describe('with the password in the address', () => {
    test.use({ httpCredentials: undefined });

    test('everything works too', async ({ view, folder, page }) => {
        const url = new URL(view.url);
        Object.assign(url, { username: 'alice', password: PASSWORD });
        const direct = new FolderPage(page, url.href);
        await direct.open();
        await direct.addFolder('a');
        await expect(direct.names()).toHaveText(['a/']);
        await direct.rename('a', 'b');
        await expect(direct.names()).toHaveText(['b/']);
        await direct.picker.setInputFiles({ name: 'c', mimeType: '', buffer: Buffer.from('content') });
        await expect(direct.names()).toHaveText(['b/', 'c']);
        await folder.write('d');
        await expect(direct.names()).toHaveCount(3);
        await expect(direct.status).toBeHidden();
    });
});

test.describe('somebody who may only add things', () => {
    test.use({ user: 'adder' });

    test('gets no buttons in the list', async ({ view, folder, page }) => {
        await folder.write('a');
        await view.open();
        await expect(page.getByRole('button')).toHaveText(['Upload files', 'New folder']);
        await expect(page.locator('#list .actions')).toHaveCount(0);
        await view.addFolder('b');
        await expect(view.names()).toHaveText(['b/', 'a']);
        await expect(page.locator('#list .actions')).toHaveCount(0);
        await view.dropFiles({ c: '' });
        await expect(view.names()).toHaveCount(3);
    });
});

test.describe('somebody who may only delete things', () => {
    test.use({ user: 'remover' });

    test('can neither rename nor upload', async ({ view, folder, page }) => {
        await folder.write('a');
        await folder.write('b');
        await view.open();
        await expect(page.getByRole('button')).toHaveText(['✕', '✕']);
        await view.remove('a');
        await expect(view.names()).toHaveText(['b']);
        expect(await folder.content()).toEqual(['b']);
    });
});

test.describe('somebody who may only read', () => {
    test.use({ user: 'reader' });

    test('sees changes, but can make none', async ({ view, folder, page }) => {
        await folder.write('a');
        await view.open();
        await folder.write('b');
        await expect(view.names()).toHaveCount(2);
        await expect(page.getByRole('button')).toHaveCount(0);
        await expect(view.picker).toHaveCount(0);
        await expect(page.locator('#list thead th')).toHaveCount(3);
    });

    test('cannot drop files, but does not leave the page either', async ({ view, folder, page }) => {
        await view.open();
        const requests = view.requests();
        const isPrevented = await page.evaluate(() => {
            const dataTransfer = new DataTransfer();
            dataTransfer.items.add(new File(['x'], 'a'));
            return ['dragover', 'drop'].map((type) => {
                const event = new DragEvent(type, { dataTransfer, bubbles: true, cancelable: true });
                document.body.dispatchEvent(event);
                return event.defaultPrevented; // or the browser would open the file
            });
        });
        expect(isPrevented).toEqual([true, true]);
        await expect(page.locator('body')).not.toHaveClass(/dropping/);
        await page.waitForTimeout(300);
        expect(requests).toEqual([]);
        expect(await folder.content()).toEqual([]);
    });
});
