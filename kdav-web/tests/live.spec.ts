import { FolderPage, isRefresh, isWatching } from './support/folder-page';
import { expect, test } from './support/test';

test('the list follows what others do', async ({ view, folder }) => {
    await view.open();
    await folder.write('a', 'x');
    await expect(view.names()).toHaveText(['a']);
    await expect(view.row('a').locator('.size')).toHaveText('1 B');
    await folder.write('a', 'xyz');
    await expect(view.row('a').locator('.size')).toHaveText('3 B');
    await folder.create('b');
    await expect(view.names()).toHaveText(['b/', 'a']);
    await folder.delete('a');
    await expect(view.names()).toHaveText(['b/']);
    await expect(view.status).toBeHidden();
});

test('two people see what the other one does', async ({ view, context }) => {
    await view.open();
    const other = new FolderPage(await context.newPage(), view.url);
    await other.open();
    await view.addFolder('a');
    await expect(other.names()).toHaveText(['a/']);
    await other.remove('a');
    await expect(view.names()).toHaveCount(0);
});

test('what has changed while the page was loading appears', async ({ view, folder, page }) => {
    // The server has written the list already, but nobody watches the folder yet.
    await page.route(isScript, async (route) => {
        await folder.write('a');
        await route.fallback();
    });
    await page.goto(view.url);
    await expect(view.names()).toHaveText(['a']);
});

test('a page that nobody sees keeps no connection', async ({ view, folder, page }) => {
    await view.open();
    const requests = view.requests('GET');
    await view.setVisible(false);
    await folder.write('a');
    await page.waitForTimeout(1000); // the list usually follows after much less
    expect(requests).toEqual([]);
    await expect(view.names()).toHaveCount(0);

    await view.setVisible(true);
    await expect(view.names()).toHaveText(['a']);
    await folder.write('b');
    await expect(view.names()).toHaveCount(2);
    await view.setVisible(true); // again, which must not make another connection
    expect(requests.filter(isWatching)).toHaveLength(1);
});

test('a lost connection comes back, and nothing is missed', async ({ slowView, slowServer, folder }) => {
    await slowView.open();
    const isBack = slowView.page.waitForRequest(isWatching);
    slowServer.disconnect();
    await folder.write('a');
    await isBack; // browsers wait for some seconds
    await expect(slowView.names()).toHaveText(['a']);
    await expect(slowView.status).toBeHidden();
    await folder.write('b');
    await expect(slowView.names()).toHaveCount(2);
});

test('the page says so if the folder is gone', async ({ view, folder }) => {
    await folder.write('a');
    await view.open();
    await folder.delete();
    await expect(view.failures.last()).toHaveText('This folder It is not there any more.', { timeout: 15_000 });
});

test('the keyboard focus stays where it is', async ({ view, folder, page }) => {
    await folder.write('b');
    await folder.write('c');
    await view.open('?C=N&O=A');
    const link = view.names().filter({ hasText: 'b' });
    await link.focus();
    await folder.write('a');
    await expect(view.row('a')).toBeVisible();
    await expect(link).toBeFocused();
    await folder.delete('b');
    await expect(view.row('b')).toHaveCount(0);
    await expect(page.locator('body')).toBeFocused();
    await view.openMenu(); // which is not in the list, and closes when it loses the focus
    await folder.write('d');
    await expect(view.row('d')).toBeVisible();
    await expect(view.menu).toBeFocused();
});

test('rows that are the same are not replaced', async ({ view, folder, page }) => {
    const date = new Date('2026-01-01');
    await folder.write('a', 'old', date);
    await view.open();
    await view.row('a').evaluate((it) => it.classList.add('marked'));
    const refreshed = page.waitForResponse((it) => isRefresh(it.request()));
    await folder.write('a', 'new', date);
    await (await refreshed).finished();
    await page.waitForTimeout(500); // the rest of what kdav says about that
    await expect(view.row('a')).toHaveClass('marked');
});

test('the list is sent only if it has changed', async ({ view, folder, page }) => {
    await folder.write('a', 'old', new Date('2026-01-01'));
    const statuses: number[] = [];
    page.on('response', (it) => isRefresh(it.request()) && statuses.push(it.status()));
    await view.open('?C=N&O=A');
    expect(statuses).toEqual([304]);

    await folder.write('a', 'new', new Date('2026-01-01')); // which looks the same
    await expect.poll(() => statuses.length).toBeGreaterThan(1);
    await page.waitForTimeout(1500); // until everything about that has been said
    expect(new Set(statuses)).toEqual(new Set([304]));

    await view.setVisible(false);
    await view.setVisible(true);
    statuses.length = 0;
    await expect.poll(() => statuses).toEqual([304]);

    statuses.length = 0;
    await view.addFolder('b'); // the page asks after its own change, and when it hears of that
    await expect(view.names()).toHaveText(['b/', 'a']);
    await page.waitForTimeout(1500);
    expect(statuses.filter((it) => it !== 304)).toHaveLength(1);

    statuses.length = 0;
    await view.search.fill('b');
    await expect(view.names()).toHaveText(['b/']);
    await view.search.fill('');
    await expect(view.names()).toHaveText(['b/', 'a']);
    expect(statuses).toEqual([304]);
});

test('only one request at a time loads the list, and the last answer is current', async ({ view, folder, page }) => {
    await view.open();
    const release = await view.hold('GET');
    const requests = view.requests('GET');
    await folder.write('a');
    await expect.poll(() => requests.length).toBe(1);
    for (const name of ['b', 'c', 'd']) {
        await folder.write(name);
        await page.waitForTimeout(300); // so that each is a change of its own
    }
    expect(requests).toHaveLength(1);
    release();
    await expect(view.names()).toHaveCount(4);
    const refreshes = () => requests.filter(isRefresh).length; // without the picture for files
    await expect.poll(refreshes).toBe(2);
    await page.waitForTimeout(300);
    expect(refreshes()).toBe(2);
});

function isScript({ pathname }: URL) {
    return pathname.includes('/.kdav-listing/') && pathname.endsWith('.js');
}
