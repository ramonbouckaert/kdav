import type { Locator } from '@playwright/test';
import type { Folder } from './support/folder';
import type { FolderPage } from './support/folder-page';
import { expect, test } from './support/test';

const names = ['a.txt', 'b.txt', 'c.txt', 'd.txt', 'e.txt'];

/** The text of the first entry, which looks like `../`. */
const PARENT = 'Parent directory/';

/** Opens a folder with files of these [names], in alphabetical order. */
async function openWithFiles(view: FolderPage, folder: Folder) {
    for (const name of names) await folder.write(name, `of ${name}`);
    await view.open('?C=N&O=A');
}

/** The middle of what is on the page. */
async function middleOf(locator: Locator) {
    const { x, y, width, height } = (await locator.boundingBox())!;
    return { x: x + width / 2, y: y + height / 2 };
}

/** Presses the button of the mouse at one place, and moves it to another. */
async function drag({ page }: FolderPage, from: { x: number; y: number }, to: { x: number; y: number }) {
    await page.mouse.move(from.x, from.y);
    await page.mouse.down();
    await page.mouse.move(to.x, to.y, { steps: 5 });
}

test('entries do not look like links, but like selected ones after a click', async ({ view, folder, page }) => {
    await openWithFiles(view, folder);
    const link = view.names().first();
    await expect(link).toHaveCSS('color', 'rgb(0, 0, 0)');
    await expect(link).toHaveCSS('text-decoration-line', 'none');
    await expect(link).toHaveCSS('cursor', 'default');
    await expect(view.selected()).toHaveCount(0);
    await link.click();
    await expect(view.selected()).toHaveText(['a.txt']);
    await expect(view.row('a.txt')).toHaveCSS('background-color', 'rgb(184, 212, 251)');
    await page.waitForTimeout(300);
    expect(page.url()).toBe(`${view.url}?C=N&O=A`);
});

test('one line is around selected entries that are next to each other', async ({ view, folder }) => {
    await openWithFiles(view, folder);
    for (const name of ['a.txt', 'b.txt', 'd.txt']) await view.row(name).click({ modifiers: ['ControlOrMeta'] });
    const lines = (name: string) => view.row(name).locator('td:first-child').evaluate((it) => {
        const { borderTopWidth, borderBottomWidth, borderTopStyle } = getComputedStyle(it, '::after');
        return [borderTopWidth, borderBottomWidth, borderTopStyle];
    });
    expect(await lines('a.txt')).toEqual(['1px', '0px', 'dotted']);
    expect(await lines('b.txt')).toEqual(['0px', '1px', 'dotted']);
    expect(await lines('d.txt')).toEqual(['1px', '1px', 'dotted']);
});

test.describe('clicks', () => {
    test('select one entry, wherever they are in its row', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.date('b.txt').click();
        await expect(view.selected()).toHaveText(['b.txt']);
        await view.names().first().click();
        await expect(view.selected()).toHaveText(['a.txt']);
        await page.mouse.click(400, 500); // below the list
        await expect(view.selected()).toHaveCount(0);
    });

    test('with Ctrl add an entry or take it away', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const click = (name: string) => view.row(name).click({ modifiers: ['ControlOrMeta'] });
        for (const name of ['d.txt', 'a.txt', 'b.txt']) await click(name);
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt', 'd.txt']);
        await click('a.txt');
        await expect(view.selected()).toHaveText(['b.txt', 'd.txt']);
        await page.mouse.click(400, 500);
        expect(page.context().pages()).toHaveLength(1); // browsers would open a link like this in a new tab
    });

    test('with Shift select everything between', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const click = (name: string) => view.row(name).locator('a').click({ modifiers: ['Shift'] });
        await click('c.txt'); // without anything to start from
        await expect(view.selected()).toHaveText(['c.txt']);
        await click('e.txt');
        await expect(view.selected()).toHaveText(['c.txt', 'd.txt', 'e.txt']);
        await click('b.txt'); // still from the first one
        await expect(view.selected()).toHaveText(['b.txt', 'c.txt']);
        expect(page.context().pages()).toHaveLength(1);
    });

    test('open things if there are two', async ({ view, folder, page }) => {
        await folder.write('folder/a.txt', 'content');
        await view.open();
        await view.date('folder').dblclick();
        await expect(view.names()).toHaveText(['a.txt']);
        await page.locator('#list tr.parent').click();
        await expect(view.selected()).toHaveText([PARENT]); // one selects this too
        await page.locator('#list tr.parent td:first-child').dblclick();
        await expect(view.names()).toHaveText(['folder/']);
    });
});

test('the keyboard opens and selects too', async ({ view, folder, page }) => {
    await openWithFiles(view, folder);
    await page.keyboard.press('ControlOrMeta+a');
    await expect(view.selected()).toHaveText(names);
    await page.keyboard.press('Escape');
    await expect(view.selected()).toHaveCount(0);
    await view.names().nth(1).click(); // so that a mouse was used before
    await view.names().first().focus();
    await page.keyboard.press('Enter');
    await expect(page.locator('body')).toHaveText('of a.txt');
});

test.describe('the arrow keys', () => {
    test('select the entry above or below everything that is selected', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const selectTwo = async () => {
            await view.row('b.txt').click();
            await view.row('d.txt').click({ modifiers: ['ControlOrMeta'] });
        };
        await selectTwo();
        await page.keyboard.press('ArrowUp');
        await expect(view.selected()).toHaveText(['a.txt']);
        for (let count = 0; count < 2; count++) { // there is nothing above this
            await page.keyboard.press('ArrowUp');
            await expect(view.selected()).toHaveText([PARENT]);
        }
        await selectTwo();
        for (let count = 0; count < 2; count++) {
            await page.keyboard.press('ArrowDown');
            await expect(view.selected()).toHaveText(['e.txt']);
        }
        await page.keyboard.press('ArrowUp');
        await page.keyboard.press('Enter');
        await expect(page.locator('body')).toHaveText('of d.txt');
    });

    test('start at one end if nothing is selected', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        for (const [key, name] of [['ArrowDown', PARENT], ['ArrowUp', 'e.txt']]) {
            await page.keyboard.press(key);
            await expect(view.selected()).toHaveText([name]);
            await page.keyboard.press('Escape');
        }
    });

    test('with Shift select more, and the opposite one takes that back', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.row('c.txt').click();
        for (const [key, selected] of [
            ['ArrowDown', ['c.txt', 'd.txt']],
            ['ArrowDown', ['c.txt', 'd.txt', 'e.txt']],
            ['ArrowDown', ['c.txt', 'd.txt', 'e.txt']], // there is nothing below
            ['ArrowUp', ['c.txt', 'd.txt']],
            ['ArrowUp', ['c.txt']],
            ['ArrowUp', ['b.txt', 'c.txt']],
            ['ArrowUp', ['a.txt', 'b.txt', 'c.txt']],
            ['ArrowDown', ['b.txt', 'c.txt']],
        ] as const) {
            await page.keyboard.press(`Shift+${key}`);
            await expect(view.selected()).toHaveText(selected);
        }
        await expect(view.row('b.txt').locator('a')).toBeFocused();
        await page.keyboard.press('ArrowDown');
        await expect(view.selected()).toHaveText(['d.txt']);
    });

    test('with Shift keep what was selected in any other way', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await page.keyboard.press('Shift+ArrowDown'); // without anything to start from
        await expect(view.selected()).toHaveText([PARENT]);
        await page.keyboard.press('Shift+ArrowDown'); // which that is never selected together with
        await expect(view.selected()).toHaveText(['a.txt']);
        await view.row('c.txt').click({ modifiers: ['ControlOrMeta'] });
        await page.keyboard.press('Shift+ArrowDown');
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt', 'd.txt']);
        await folder.delete('d.txt'); // so that there is nothing to take back
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt']);
        await page.keyboard.press('Shift+ArrowUp');
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt']);
        await page.keyboard.press('Shift+ArrowDown');
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt', 'e.txt']);
    });

    test('mark the row, and not the name in it as well', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        for (let count = 0; count < 2; count++) await page.keyboard.press('ArrowDown');
        const link = view.row('a.txt').locator('a');
        await expect(link).toBeFocused();
        await expect(link).toHaveCSS('outline-style', 'none');
        await page.keyboard.press('Tab'); // to one that is not selected, where nothing else shows the focus
        const next = view.row('b.txt').locator('a');
        await expect(next).toBeFocused();
        await expect(next).not.toHaveCSS('outline-style', 'none');
    });

    test('lead to the parent directory', async ({ view, folder, page }) => {
        await folder.create('folder');
        await page.goto(`${view.url}folder/`);
        await page.keyboard.press('ArrowDown');
        await expect(view.selected()).toHaveText([PARENT]);
        await page.keyboard.press('Enter');
        await expect(view.names()).toHaveText(['folder/']);
    });

    test('scroll only to what they select', async ({ view, folder, page }) => {
        for (let index = 0; index < 100; index++) await folder.write(`${index}`);
        await view.open();
        await view.rows.first().click();
        await page.keyboard.press('ArrowDown');
        expect(await page.evaluate(() => scrollY)).toBe(0);
        await page.keyboard.press('Escape');
        await page.keyboard.press('ArrowUp');
        await expect(view.names().last()).toBeInViewport({ ratio: 1 });
    });

    test('leave the list alone in a question', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.choose('Rename', 'b.txt');
        await page.keyboard.press('ArrowDown');
        await expect(view.selected()).toHaveText(['b.txt']);
    });
});

test.describe('without the menu', () => {
    for (const key of ['Delete', 'Backspace']) {
        test(`${key} asks whether to delete what is selected`, async ({ view, folder, page }) => {
            await openWithFiles(view, folder);
            await view.row('b.txt').click();
            await page.keyboard.press(key);
            await expect(view.dialog.locator('p')).toHaveText('Delete “b.txt”?');
            await page.keyboard.press(key); // which does nothing there
            await expect(view.dialog).toHaveCount(1);
            await view.answer('Cancel');
            await expect(view.dialog).toHaveCount(0);
            await page.keyboard.press('Shift+ArrowDown');
            await page.keyboard.press(key);
            await expect(view.dialog.locator('p')).toHaveText('Delete these 2 items?');
            await view.answer('Delete');
            await expect(view.names()).toHaveText(['a.txt', 'd.txt', 'e.txt']);
        });
    }

    test('R asks for a new name', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.row('b.txt').click();
        await page.keyboard.press('r');
        const input = view.dialog.getByRole('textbox');
        await expect(input).toBeFocused();
        await expect(input).toHaveValue('b.txt'); // and not the letter
        await page.keyboard.type('rr');
        await page.keyboard.press('Backspace'); // which only changes the name
        await expect(input).toHaveValue('r.txt');
        await page.keyboard.press('Enter');
        await expect(view.names()).toHaveText(['a.txt', 'c.txt', 'd.txt', 'e.txt', 'r.txt']);
        expect(await folder.read('r.txt')).toBe('of b.txt');
    });

    test('the keys do nothing where the menu would not either', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const pressAll = async (...keys: string[]) => {
            for (const key of keys) await page.keyboard.press(key);
            await expect(view.dialog).toHaveCount(0);
        };
        await pressAll('r', 'Delete', 'Backspace'); // nothing is selected
        await page.locator('#list tr.parent').click();
        await pressAll('r', 'Delete', 'Backspace');
        await page.keyboard.press('ControlOrMeta+a');
        await pressAll('r'); // several cannot have the same name
        expect(page.url()).toBe(`${view.url}?C=N&O=A`);
    });

    test('Ctrl and R is left to the browser', async ({ view, folder }) => {
        await openWithFiles(view, folder);
        await view.row('b.txt').click();
        const isPrevented = await view.names().first().evaluate((it) => !it.dispatchEvent(
            new KeyboardEvent('keydown', { key: 'r', ctrlKey: true, bubbles: true, cancelable: true })));
        expect(isPrevented).toBe(false);
        await expect(view.dialog).toHaveCount(0);
    });
});

test.describe('dragging', () => {
    test('draws a box, and selects what is in it', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const box = page.locator('#box');
        const from = await middleOf(view.row('b.txt').locator('a')); // which browsers would drag
        const to = await middleOf(view.date('d.txt'));
        await drag(view, from, to);
        await expect(view.selected()).toHaveText(['b.txt', 'c.txt', 'd.txt']);
        const drawn = (await box.boundingBox())!;
        expect(drawn.x).toBeCloseTo(from.x, 0);
        expect(drawn.y).toBeCloseTo(from.y, 0);
        expect(drawn.width).toBeCloseTo(to.x - from.x, 0);
        expect(drawn.height).toBeCloseTo(to.y - from.y, 0);
        const { x, y } = await middleOf(view.row('a.txt'));
        await page.mouse.move(x, y); // up, to the other side of where it started
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
        await page.mouse.up();
        await expect(box).toHaveCount(0);
        await page.waitForTimeout(300); // the browser takes this for a click
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
        expect(await page.evaluate(() => getSelection()!.toString())).toBe('');
        expect(page.url()).toBe(`${view.url}?C=N&O=A`);
    });

    test('works from below the list, and selects nothing there', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.names().first().click();
        await drag(view, { x: 500, y: 500 }, { x: 400, y: 400 });
        await expect(view.selected()).toHaveCount(0);
        await page.mouse.move(300, (await middleOf(view.row('d.txt'))).y);
        await expect(view.selected()).toHaveText(['d.txt', 'e.txt']);
        await page.mouse.up();
    });

    test('with Ctrl keeps what was selected', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.names().first().click();
        await page.keyboard.down('Control');
        await drag(view, await middleOf(view.row('c.txt')), await middleOf(view.row('d.txt')));
        await page.mouse.up();
        await page.keyboard.up('Control');
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt', 'd.txt']);
    });

    test('scrolls at the edge of the window', async ({ view, folder, page }) => {
        for (let index = 0; index < 100; index++) await folder.write(`${index}`);
        await view.open();
        const { height } = page.viewportSize()!;
        await drag(view, await middleOf(view.rows.nth(1)), { x: 300, y: height - 5 });
        await expect(view.selected()).toHaveCount(99);
        await page.mouse.up();
        await expect(view.selected()).toHaveCount(99);
    });

    test('draws nothing over the header of the page', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const box = page.locator('#box');
        const header = (await page.locator('h1').boundingBox())!;
        const from = await middleOf(view.row('b.txt'));
        await drag(view, from, { x: from.x + 50, y: header.y + 5 });
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
        const drawn = (await box.boundingBox())!;
        expect(drawn.y).toBeCloseTo(header.y + header.height, 0);
        expect(drawn.y + drawn.height).toBeCloseTo(from.y, 0);
        await page.mouse.up();

        await drag(view, { x: from.x, y: header.y + 5 }, from); // from the header itself
        await expect(box).toHaveCount(0);
        await page.mouse.up();
    });

    test('draws nothing over the status', async ({ view, folder, page }) => {
        for (let index = 0; index < 100; index++) await folder.write(`${index}`);
        await view.open();
        await view.addFolder('0'); // which fails
        await expect(view.failures).toHaveCount(1);
        const box = page.locator('#box');
        const status = (await view.status.boundingBox())!;
        const bottomOfBox = async () => {
            const { y, height } = (await box.boundingBox())!;
            return y + height;
        };
        await drag(view, { x: 200, y: status.y - 60 }, { x: 300, y: status.y + status.height / 2 });
        expect(await bottomOfBox()).toBeCloseTo(status.y, 0);
        await expect.poll(() => page.evaluate(() => scrollY)).toBeGreaterThan(300); // to what is behind it
        expect(await bottomOfBox()).toBeCloseTo(status.y, 0);
        await page.mouse.up();

        await drag(view, { x: 200, y: status.y - 60 }, { x: 300, y: 5 });
        await expect.poll(() => page.evaluate(() => scrollY)).toBe(0);
        expect(await bottomOfBox()).toBeCloseTo(status.y, 0); // although it started further down
        await page.mouse.up();
        const last = view.selected().last();
        expect((await last.boundingBox())!.y).toBeGreaterThan(status.y);
    });

    test('with another button does nothing', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const { x, y } = await middleOf(view.row('b.txt'));
        await page.mouse.move(x, y);
        await page.mouse.down({ button: 'middle' });
        await page.mouse.move(x, y + 40, { steps: 5 });
        await expect(page.locator('#box')).toHaveCount(0);
        await page.mouse.up({ button: 'middle' });
        await expect(view.selected()).toHaveCount(0);
    });

    test('selects no text in a failure or a question, but some in the field for a name', async ({
        view, folder, page,
    }) => {
        await folder.write('a');
        await view.open();
        const selectIn = async (place: Locator) => {
            const { x, y, height } = (await place.boundingBox())!;
            await drag(view, { x: x + 1, y: y + height / 2 }, { x: x + 200, y: y + height / 2 });
            await expect(page.locator('#box')).toHaveCount(0);
            await page.mouse.up();
            return page.evaluate(() => getSelection()!.toString());
        };
        await view.addFolder('a');
        expect(await selectIn(view.failures)).toBe('');

        await view.choose('Delete', 'a');
        expect(await selectIn(view.dialog.locator('p'))).toBe('');
        await view.answer('Cancel');

        await view.choose('Rename', 'a');
        const input = view.dialog.getByRole('textbox');
        await input.fill('some name');
        await selectIn(input);
        const selected = await input.evaluate((it: HTMLInputElement) =>
            it.value.slice(it.selectionStart!, it.selectionEnd!));
        expect(selected).toBe('some name');
    });
});

test('the selection stays when the list changes, without what is gone', async ({ view, folder }) => {
    await openWithFiles(view, folder);
    await view.row('b.txt').click();
    await view.row('d.txt').click({ modifiers: ['Shift'] });
    await folder.delete('c.txt');
    await expect(view.names()).toHaveCount(4);
    await expect(view.selected()).toHaveText(['b.txt', 'd.txt']);
    await folder.write('c.txt');
    await expect(view.names()).toHaveCount(5);
    await expect(view.selected()).toHaveText(['b.txt', 'd.txt']);
});

test.describe('the parent directory is never selected with something else', () => {
    test('by clicks', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const parent = page.locator('#list tr.parent');
        const withCtrl = { modifiers: ['ControlOrMeta' as const] };
        await parent.click(withCtrl);
        await expect(view.selected()).toHaveText([PARENT]);
        await parent.click(withCtrl);
        await expect(view.selected()).toHaveCount(0);
        await parent.click(withCtrl);
        await view.row('c.txt').click(withCtrl);
        await expect(view.selected()).toHaveText(['c.txt']);
        await parent.click(withCtrl);
        await expect(view.selected()).toHaveText(['c.txt']);
        await parent.click({ modifiers: ['Shift'] });
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt', 'c.txt']);
        await parent.click();
        await expect(view.selected()).toHaveText([PARENT]);
        await view.row('b.txt').click({ modifiers: ['Shift'] });
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
    });

    test('by dragging', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        const { x, y } = await middleOf(page.locator('#list tr.parent'));
        await drag(view, { x, y }, { x: x + 50, y });
        await expect(view.selected()).toHaveText([PARENT]);
        await page.mouse.move(x, (await middleOf(view.row('b.txt'))).y);
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
        await page.mouse.up();
    });

    test('by the keyboard', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.row('b.txt').click();
        for (let count = 0; count < 3; count++) await page.keyboard.press('Shift+ArrowUp');
        await expect(view.selected()).toHaveText(['a.txt', 'b.txt']);
        await page.keyboard.press('ArrowUp'); // without Shift, it is the next one
        await expect(view.selected()).toHaveText([PARENT]);
    });

    test('not even in an empty folder', async ({ view, page }) => {
        await view.open();
        await page.keyboard.press('ControlOrMeta+a');
        await expect(view.selected()).toHaveCount(0);
    });
});

test.describe('the menu', () => {
    test('is for everything that is selected', async ({ view, folder }) => {
        await openWithFiles(view, folder);
        await view.openMenu('a.txt');
        await expect(view.selected()).toHaveText(['a.txt']);
        await expect(view.menuItems).toHaveText(['Download', 'Rename', 'Delete', 'Upload files', 'New folder']);
        await view.page.keyboard.press('Escape');
        await view.row('c.txt').click({ modifiers: ['ControlOrMeta'] });
        await view.openMenu('c.txt');
        await expect(view.selected()).toHaveText(['a.txt', 'c.txt']);
        await expect(view.menuItems).toHaveText(['Delete', 'Upload files', 'New folder']);
        await view.page.keyboard.press('Escape'); // or the menu would cover the next one
        await view.openMenu('e.txt'); // which is not one of them
        await expect(view.selected()).toHaveText(['e.txt']);
        await expect(view.menuItems.first()).toHaveText('Download');
        await view.openMenu();
        await expect(view.selected()).toHaveCount(0);
        await expect(view.menuItems).toHaveText(['Upload files', 'New folder']);
    });

    test('deletes several files at once', async ({ view, folder }) => {
        await openWithFiles(view, folder);
        await view.row('b.txt').click();
        await view.row('d.txt').click({ modifiers: ['Shift'] });
        await view.choose('Delete', 'c.txt');
        await expect(view.dialog.locator('p')).toHaveText('Delete these 3 items?');
        await view.answer('Cancel');
        expect(await folder.content()).toEqual(names);
        await view.remove('c.txt');
        await expect(view.names()).toHaveText(['a.txt', 'e.txt']);
        await expect(view.selected()).toHaveCount(0);
        await expect(view.status).toBeHidden();
        expect(await folder.content()).toEqual(['a.txt', 'e.txt']);
    });

    test('has nothing for the parent directory', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await page.keyboard.press('ControlOrMeta+a');
        await page.locator('#list tr.parent').click({ button: 'right' });
        await expect(view.selected()).toHaveText([PARENT]);
        await expect(view.menuItems).toHaveText(['Upload files', 'New folder']);
    });

    test('says that folders are deleted with everything in them', async ({ view, folder, page }) => {
        await folder.write('folder/a');
        await folder.write('b');
        await view.open();
        await page.keyboard.press('ControlOrMeta+a');
        await view.choose('Delete', 'b');
        await expect(view.dialog.locator('p')).toHaveText('Delete these 2 items, and everything in the folders?');
        await view.answer('Delete');
        await expect(view.names()).toHaveCount(0);
        expect(await folder.content()).toEqual([]);
    });

    test('says everything that could not be deleted', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.intercept('DELETE', (route) =>
            /[bd]\.txt$/.test(route.request().url()) ? route.fulfill({ status: 423 }) : route.fallback());
        await page.keyboard.press('ControlOrMeta+a');
        await view.remove('a.txt');
        await expect(view.failures).toHaveText(['b.txt Somebody has locked it.', 'd.txt Somebody has locked it.']);
        await expect(view.names()).toHaveText(['b.txt', 'd.txt']);
        await expect(view.selected()).toHaveText(['b.txt', 'd.txt']);
    });

    test('does not go on without a connection', async ({ view, folder, page }) => {
        await openWithFiles(view, folder);
        await view.intercept('DELETE', (route) => route.abort());
        const requests = view.requests('DELETE');
        await page.keyboard.press('ControlOrMeta+a');
        await view.remove('a.txt');
        await expect(view.failures).toHaveText(['a.txt The connection to the server was lost.']);
        await page.waitForTimeout(300);
        expect(requests).toHaveLength(1);
    });
});
