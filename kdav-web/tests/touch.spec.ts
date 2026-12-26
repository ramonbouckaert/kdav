import type { Page } from '@playwright/test';
import { expect, test } from './support/test';

test.use({ hasTouch: true, isMobile: async ({ browserName }, use) => use(browserName === 'chromium') });
test.skip(({ browserName }) => browserName !== 'chromium', 'Only Chromium lets a test keep a finger on the screen.');

type Point = { x: number; y: number };

/** Puts a finger on the screen, and returns functions that move it and lift it. */
async function touch(page: Page, point: Point) {
    const browser = await page.context().newCDPSession(page);
    const send = (type: 'touchStart' | 'touchMove' | 'touchEnd', touchPoints: Point[]) =>
        browser.send('Input.dispatchTouchEvent', { type, touchPoints });
    await send('touchStart', [point]);
    return { move: (to: Point) => send('touchMove', [to]), lift: () => send('touchEnd', []) };
}

/** Keeps the event that Chromium makes of a long press from the page, because Safari on iPhones makes none. */
const withoutEvent = (page: Page) => page.addInitScript(() => {
    addEventListener('contextmenu', (event) => {
        if (!event.isTrusted) return;
        event.preventDefault();
        event.stopImmediatePropagation();
    }, { capture: true });
});

for (const [browser, prepare] of [['Android', async () => {}], ['an iPhone', withoutEvent]] as const) {
    test.describe(`a long press on ${browser}`, () => {
        test.beforeEach(({ page }) => prepare(page));

        test('opens the menu, and nothing else', async ({ view, folder, page }) => {
            await folder.write('a.txt');
            await view.open();
            const { x, y } = (await view.names().boundingBox())!;
            const finger = await touch(page, { x: x + 5, y: y + 5 });
            await expect(view.menuItems).toHaveText(['Download', 'Rename', 'Delete', 'Upload files', 'New folder']);
            await page.waitForTimeout(500); // the other event could come after the first
            await finger.lift();
            await page.waitForTimeout(300); // a click would follow by then
            await expect(view.menu).toHaveCount(1);
            await expect(view.menu).toBeFocused(); // so nothing looks chosen
            expect(page.url()).toBe(view.url);
            await view.menuItems.filter({ hasText: 'Rename' }).tap();
            await expect(view.dialog).toContainText('New name for “a.txt”:');
        });

        test('works beside the list', async ({ view, page }) => {
            await view.open();
            const finger = await touch(page, { x: 100, y: 400 });
            await expect(view.menuItems).toHaveText(['Upload files', 'New folder']);
            await finger.lift();
            await expect(view.menu).toBeVisible();
        });
    });
}

test('a touch beside the menu only closes it', async ({ view, folder, page }) => {
    await folder.write('a.txt');
    await view.open();
    const finger = await touch(page, { x: 100, y: 400 });
    await expect(view.menu).toBeVisible();
    await finger.lift();
    await view.names().tap();
    await expect(view.menu).toHaveCount(0);
    await page.waitForTimeout(300);
    expect(page.url()).toBe(view.url);
    await view.names().tap(); // which works as always after that
    await expect(page).toHaveURL(/\/a\.txt$/);
});

test('a touch selects what it opens', async ({ view, folder, page }) => {
    for (const name of ['a.txt', 'b.txt']) await folder.write(name);
    await view.open('?C=N&O=A');
    const opened: string[] = [];
    await page.route(/\.txt$/, async (route) => {
        opened.push(route.request().url().split('/').at(-1)!);
        await route.fulfill({ status: 204 }); // with this, browsers stay on the page
    });
    for (const name of ['a.txt', 'b.txt']) {
        await view.row(name).locator('a').tap();
        await expect(view.selected()).toHaveText([name]);
        await expect.poll(() => opened.at(-1)).toBe(name);
    }
    expect(opened).toHaveLength(2);
    await page.touchscreen.tap(100, 400); // beside the list
    await expect(view.selected()).toHaveCount(0);
});

test('scrolling and short touches open no menu', async ({ view, page }) => {
    await withoutEvent(page); // which has its own idea of what a long press is
    await view.open();
    const scrolling = await touch(page, { x: 100, y: 400 });
    await scrolling.move({ x: 100, y: 370 });
    await page.waitForTimeout(700);
    await expect(view.menu).toHaveCount(0);
    await scrolling.lift();
    await (await touch(page, { x: 100, y: 400 })).lift();
    await page.waitForTimeout(700);
    await expect(view.menu).toHaveCount(0);
});

test('text boxes are large enough that Safari does not zoom in on them', async ({ view, folder, page }) => {
    await page.setViewportSize({ width: 375, height: 667 });
    await folder.write('a.txt');
    await view.open();
    const isLargeEnough = (box: Element) => parseFloat(getComputedStyle(box).fontSize) >= 16;
    expect(await view.search.evaluate(isLargeEnough)).toBe(true);
    const header = (await page.locator('h1').boundingBox())!;
    const search = (await view.search.boundingBox())!;
    expect(search.y).toBeGreaterThan(header.y);
    expect(search.y + search.height).toBeLessThan(header.y + header.height);
    await view.choose('Rename', 'a.txt');
    expect(await view.dialog.getByRole('textbox').evaluate(isLargeEnough)).toBe(true);
});
