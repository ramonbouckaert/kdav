import { readFile } from 'node:fs/promises';
import { isMenuLeftToBrowser } from './support/folder-page';
import { expect, test } from './support/test';

const forFolder = ['Upload files', 'New folder'];

test('the menu has what is possible with the thing under the mouse', async ({ view, folder, page }) => {
    await folder.write('file');
    await folder.create('folder');
    await view.open();
    await view.openMenu('file');
    await expect(view.menuItems).toHaveText(['Download', 'Rename', 'Delete', ...forFolder]);
    await expect(view.menu.getByRole('separator')).toHaveCount(1);
    await view.openMenu('folder'); // which closes the other one
    await expect(view.menuItems).toHaveText(['Rename', 'Delete', ...forFolder]);
    for (const place of ['h1', '#list thead', '#list tr.parent']) {
        await page.keyboard.press('Escape'); // or the menu could cover the next place
        await page.locator(place).click({ button: 'right', position: { x: 2, y: 2 } });
        await expect(view.menuItems).toHaveText(forFolder);
        await expect(view.menu.getByRole('separator')).toHaveCount(0);
    }
});

test('the menu opens below the list too', async ({ view, page }) => {
    await view.open();
    const { width, height } = page.viewportSize()!;
    await page.mouse.click(width / 2, height / 2, { button: 'right' });
    await expect(view.menuItems).toHaveText(forFolder);
    expect(await view.menu.boundingBox()).toMatchObject({ x: width / 2, y: height / 2 });
});

test('the menu is never outside the window', async ({ view, page }) => {
    await view.open();
    const { width, height } = page.viewportSize()!;
    await page.mouse.click(width - 2, height - 2, { button: 'right' });
    const box = (await view.menu.boundingBox())!;
    expect(box.x).toBeGreaterThan(0);
    expect(box.y).toBeGreaterThan(0);
    expect(box.x + box.width).toBeLessThanOrEqual(width);
    expect(box.y + box.height).toBeLessThanOrEqual(height);
});

test('the menu closes without doing anything', async ({ view, folder, page }) => {
    await folder.write('a');
    await view.open();
    const requests = view.requests();
    for (const close of [
        () => page.keyboard.press('Escape'),
        () => page.keyboard.press('Tab'),
        () => page.locator('h1').click(),
        () => page.setViewportSize({ width: 700, height: 500 }),
    ]) {
        await view.openMenu('a');
        await expect(view.menu).toBeVisible();
        await close();
        await expect(view.menu).toHaveCount(0);
    }
    await expect(view.dialog).toHaveCount(0);
    expect(requests).toEqual([]);
});

test('the menu closes if somebody scrolls', async ({ view, folder, page }) => {
    for (let index = 0; index < 100; index++) await folder.write(`${index}`);
    await view.open();
    await view.openMenu();
    await expect(view.menu).toBeVisible();
    await page.mouse.wheel(0, 200);
    await expect(view.menu).toHaveCount(0);
});

test('the menu works with the keyboard', async ({ view, folder, page }) => {
    await folder.write('a');
    await view.open();
    await view.names().focus();
    // Browsers without a window do not turn the key for the menu into this event.
    const open = () => view.names().evaluate((it) =>
        it.dispatchEvent(new MouseEvent('contextmenu', { button: 0, bubbles: true, cancelable: true })));
    const item = (name: string) => view.menu.getByRole('menuitem', { name });
    await open();
    await expect(item('Download')).toBeFocused();
    for (const [key, name] of [
        ['ArrowDown', 'Rename'], ['End', 'New folder'], ['ArrowDown', 'Download'], ['ArrowUp', 'New folder'],
        ['ArrowUp', 'Upload files'], ['Home', 'Download'],
    ]) {
        await page.keyboard.press(key);
        await expect(item(name)).toBeFocused();
    }
    await page.keyboard.press('Escape');
    await expect(view.names()).toBeFocused();

    await open();
    await page.keyboard.press('ArrowDown');
    await page.keyboard.press('Enter');
    await expect(view.dialog).toContainText('New name for “a”:');
    await page.keyboard.press('Escape');
    await expect(view.names()).toBeFocused();
});

test('only the item under the mouse is marked', async ({ view, folder, page }) => {
    await folder.write('a');
    await view.open();
    await view.openMenu('a');
    await expect(view.menu).toBeFocused();
    for (const key of ['ArrowUp', 'ArrowDown']) await page.keyboard.press(key);
    await expect(view.menuItems.first()).toBeFocused();
    await view.menuItems.nth(2).hover();
    await expect(view.menuItems.nth(2)).toBeFocused();
    await page.locator('h1').hover();
    await expect(view.menu).toBeFocused();
});

test('people can still get the menu of the browser', async ({ view, folder }) => {
    await folder.write('a');
    await view.open();
    expect(await view.names().evaluate(isMenuLeftToBrowser)).toBe(false);
    expect(await view.menu.evaluate(isMenuLeftToBrowser)).toBe(false); // which would cover this one
    await view.page.keyboard.press('Escape');
    expect(await view.names().evaluate(isMenuLeftToBrowser, true)).toBe(true);
    await view.addFolder('a');
    expect(await view.failures.evaluate(isMenuLeftToBrowser)).toBe(true);
    await view.choose('Rename', 'a');
    expect(await view.dialog.getByRole('textbox').evaluate(isMenuLeftToBrowser)).toBe(true);
    await expect(view.menu).toHaveCount(0);
});

test.describe('downloading', () => {
    test('saves a file, even one that the browser could show', async ({ view, folder, page }) => {
        const names = ['a.txt', '100% #1?.html', 'ünï 日本'];
        for (const name of names) await folder.write(name, `of ${name}`);
        await view.open();
        for (const name of names) {
            const download = page.waitForEvent('download');
            await view.choose('Download', name);
            // Browsers replace what some systems do not allow in names, and Firefox some more.
            const saved = (await download).suggestedFilename();
            expect([name.replace('?', '_'), name.replace(/[?%]/g, '_')]).toContain(saved);
            expect(await readFile(await (await download).path(), 'utf8')).toBe(`of ${name}`);
        }
        expect(page.url()).toBe(view.url);
        await expect(view.status).toBeHidden();
    });

    test('does not interrupt an upload', async ({ view, folder, page }) => {
        await folder.write('a', 'content');
        await view.open();
        const release = await view.hold('PUT');
        await view.picker.setInputFiles({ name: 'b', mimeType: '', buffer: Buffer.from('') });
        await expect(view.status).toContainText('Uploading b');
        const download = page.waitForEvent('download');
        await view.choose('Download', 'a');
        expect(await readFile(await (await download).path(), 'utf8')).toBe('content');
        await expect(view.status).toContainText('Uploading b');
        release();
        await expect(view.names()).toHaveCount(2);
    });

    test('says why it is not possible', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await view.setVisible(false); // or it would disappear at once
        await folder.delete('a');
        await view.choose('Download', 'a');
        await expect(view.failures).toHaveText(['a It is not there any more.']);
    });
});
