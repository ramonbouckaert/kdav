import { FolderPage, isRefresh, isWatching } from './support/folder-page';
import { expect, test } from './support/test';

test('the list follows what others do', async ({ view, folder }) => {
    await view.open();
    await folder.write('a', 'x');
    await expect(view.names()).toHaveText(['a']);
    await expect(view.size('a')).toHaveText('1 B');
    await folder.write('a', 'xyz');
    await expect(view.size('a')).toHaveText('3 B');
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

test('the list is live again after a proxy could not reach the server', async ({
    slowView, slowServer, folder, page,
}) => {
    test.slow(); // it takes some seconds until the browser and then the page ask again
    await slowView.open();
    const refusal = () => page.waitForResponse((it) => isWatching(it.request()) && it.status() === 502);
    const first = refusal();
    slowServer.isUnavailable = true; // as while kdav starts again
    slowServer.disconnect();
    await first; // after which the browser does not try again
    await expect(slowView.failures).toHaveText(['This folder The server answered with the status 502.']);
    await refusal();
    slowServer.isUnavailable = false;
    await folder.write('a');
    await expect(slowView.names()).toHaveText(['a'], { timeout: 10_000 });
    await expect(slowView.status).toBeHidden(); // it is not true any more
    await folder.write('b');
    await expect(slowView.names()).toHaveCount(2);
});

test('the page says why the list is not current, for as long as that is true', async ({
    slowView, slowServer, folder,
}) => {
    test.slow();
    await folder.write('a');
    await slowView.open();
    await folder.delete();
    const gone = ['This folder It is not there any more.'];
    await expect(slowView.failures).toHaveText(gone, { timeout: 15_000 });
    slowServer.isUnavailable = true;
    const unavailable = ['This folder The server answered with the status 502.'];
    await expect(slowView.failures).toHaveText(unavailable, { timeout: 15_000 });
    slowServer.isUnavailable = false;
    await expect(slowView.failures).toHaveText(gone, { timeout: 10_000 });
    await slowView.button('Close').click();
    await folder.write('b');
    await expect(slowView.names()).toHaveText(['b'], { timeout: 10_000 });
    await expect(slowView.status).toBeHidden();
});

test('a reason that somebody has closed comes back only if they do something', async ({ view, folder, page }) => {
    test.slow();
    await folder.write('a');
    await view.open();
    const questions = view.requests('HEAD');
    await folder.delete();
    const gone = 'This folder It is not there any more.';
    await expect(view.failures).toHaveText([gone], { timeout: 15_000 });
    await view.button('Close').click();
    await expect.poll(() => questions.length, { timeout: 20_000 }).toBe(2); // each time, it was still gone
    await page.waitForTimeout(500);
    await expect(view.status).toBeHidden();
    await view.addFolder('new');
    await expect(view.failures).toHaveText(['new The folder that it belongs in is not there any more.', gone]);
});

test('the page does not keep asking if somebody has to log in', async ({ view, page }) => {
    // The browser would ask for a password every time.
    await page.route(({ search }) => search === '?action=watch', (route) => route.fulfill({ status: 401 }));
    const questions = view.requests('HEAD');
    await view.open();
    await expect.poll(() => questions.length, { timeout: 10_000 }).toBe(1);
    await page.waitForTimeout(3500); // it would have asked again
    expect(questions).toHaveLength(1);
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

test('rows are sent only if they have changed', async ({ view, folder, page }) => {
    await folder.write('a', 'old', new Date('2026-01-01'));
    const answers: Promise<string>[] = [];
    page.on('response', (it) => isRefresh(it.request()) && answers.push(it.text()));
    /** The rows that have come since the last time. */
    const newRows = async () => (await Promise.all(answers.splice(0))).flatMap((it) => it.split('<tr').slice(1))
        .filter((it) => !/^ data-(keep=\d+-\d+|version=[0-9a-f]{32})>$/.test(it));
    await view.open('?C=N&O=A');
    expect(answers).toHaveLength(1);
    expect(await newRows()).toEqual([]);

    await folder.write('a', 'new', new Date('2026-01-01')); // which looks the same
    await expect.poll(() => answers.length).toBeGreaterThan(0);
    await page.waitForTimeout(1500); // until everything about that has been said
    // Between writing the file and setting its time, it looked different.
    expect((await newRows()).every((it) => it.includes('>a<'))).toBe(true);

    await view.addFolder('b'); // the page asks after its own change, and when it hears of that
    await expect(view.names()).toHaveText(['b/', 'a']);
    await page.waitForTimeout(1500);
    const rows = await newRows();
    expect(rows).toHaveLength(1);
    expect(rows[0]).toContain('>b/<');

    await view.search.fill('b');
    await expect(view.names()).toHaveText(['b/']);
    await view.search.fill('');
    await expect(view.names()).toHaveText(['b/', 'a']);
    expect(await newRows()).toEqual([]);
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

test('only the rows that have changed are sent, and the list is the same as a new one', async ({
    view, folder, page,
}) => {
    const day = (it: number) => new Date(Date.UTC(2026, 0, it));
    for (let it = 1; it <= 20; it++) await folder.write(`file ${it}`, 'x', day(it));
    const answers: Promise<number>[] = [];
    page.on('response', (it) => {
        if (isRefresh(it.request()) && it.ok()) answers.push(it.text().then((text) => text.length));
    });
    await view.open();
    const all = await page.locator('#list tbody').innerHTML();
    const rows = () => view.rows.evaluateAll((all) => all.map((it) => it.outerHTML));
    await view.names().nth(9).focus();
    const focused = await view.names().nth(9).textContent();
    for (const row of await view.rows.all()) await row.evaluate((it) => Object.assign(it, { isOld: true }));

    const changes = [
        () => folder.write('new', 'x', day(10)), // in the middle
        () => folder.write('file 1', 'longer', day(30)), // from the end to the start
        () => folder.write('file 20', 'longer', day(1)), // and the other way
        () => folder.delete('file 5'),
        () => folder.create('folder'),
    ];
    for (const change of changes) {
        const count = answers.length;
        await change();
        await expect.poll(() => answers.length).toBeGreaterThan(count);
        await page.waitForTimeout(1200); // until everything about that has been said
    }
    for (const size of await Promise.all(answers)) expect(size).toBeLessThan(all.length / 4);
    const isOld = await view.rows.evaluateAll((all) => all.map((it) => 'isOld' in it));
    expect(isOld.filter((it) => it)).toHaveLength(17); // all but the two that were replaced and the one that is gone
    await expect(view.names().filter({ hasText: new RegExp(`^${focused}$`) })).toBeFocused();
    const shown = await rows();
    await view.open();
    expect(shown).toEqual(await rows());
});

test('the whole list comes if the server does not know the old one', async ({ view, folder, page }) => {
    await folder.write('a');
    await page.route((url) => url.search.includes('action=rows'), (route) => route.fallback({
        url: route.request().url().replace(/since=.*/, 'since=0'),
    }));
    const answers: Promise<string>[] = [];
    page.on('response', (it) => isRefresh(it.request()) && answers.push(it.text()));
    await view.open('?C=N&O=A');
    await folder.write('b');
    await expect(view.names()).toHaveText(['a', 'b']);
    expect((await Promise.all(answers)).some((it) => it.includes('data-keep'))).toBe(false);
});

function isScript({ pathname }: URL) {
    return pathname.includes('/.kdav-listing/') && pathname.endsWith('.js');
}
