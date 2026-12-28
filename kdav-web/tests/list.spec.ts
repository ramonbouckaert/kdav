import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { expect, test } from './support/test';

test.describe('times', () => {
    test.use({ timezoneId: 'Asia/Kolkata' });

    test('are those where the user is', async ({ view, folder }) => {
        await folder.write('midnight', '', new Date('2026-01-04T18:30:00Z'));
        await folder.write('afternoon', '', new Date('2025-07-15T10:05:59Z'));
        await view.open();
        await expect(view.date('midnight')).toHaveText('05 Jan 2026 00:00');
        await expect(view.date('afternoon')).toHaveText('15 Jul 2025 15:35');
    });

    test('are so after a change too', async ({ view, folder }) => {
        await view.open();
        await folder.write('new', '', new Date('2026-01-04T18:30:00Z'));
        await expect(view.date('new')).toHaveText('05 Jan 2026 00:00');
    });
});

test('nothing is in the way before something happens', async ({ view }) => {
    await view.open();
    await expect(view.status).toBeHidden();
    await expect(view.dialog).toHaveCount(0);
    await expect(view.menu).toHaveCount(0);
    await expect(view.page.getByRole('button')).toHaveCount(0);
    await expect(view.picker).toBeHidden();
});

test('every kind of file has a picture, without another request', async ({ view, folder, page }) => {
    const extensions = ['zip', 'png', 'mp4', 'mp3', 'html', 'pdf', 'exe', 'txt'];
    for (const extension of extensions) await folder.write(`a.${extension}`);
    await folder.create('folder');
    const statuses = new Map<string, number>();
    page.on('response', (it) => {
        if (it.url().includes('/.kdav-listing/')) statuses.set(it.url(), it.status());
    });
    await view.open();
    const pictures = await view.names().evaluateAll((links) =>
        links.map((it) => getComputedStyle(it, '::before').backgroundImage));
    expect(new Set(pictures).size).toBe(extensions.length + 1); // and the one for folders
    expect(pictures.filter((it) => !it.startsWith('url("data:image/webp;base64,'))).toEqual([]);
    // A style, a script and the picture of the drive.
    expect([...statuses.values()]).toEqual([200, 200, 200]);
});

test('the order stays the same after a change', async ({ view, folder }) => {
    await folder.write('a');
    await folder.write('c');
    for (const [query, names] of [['?C=N&O=A', ['a', 'b', 'c']], ['?C=N&O=D', ['c', 'b', 'a']]] as const) {
        await view.open(query);
        await folder.write('b');
        await expect(view.names()).toHaveText(names);
        await folder.delete('b');
        await expect(view.names()).toHaveText(names.filter((it) => it !== 'b'));
    }
});

test('links lead to folders and files', async ({ view, folder, page }) => {
    await folder.write('100% & more/a #1?.txt', 'content');
    await view.open('?C=N&O=A');
    await view.names().dblclick();
    await expect(view.names()).toHaveText(['a #1?.txt']);
    expect(new URL(page.url()).search).toBe('?C=N&O=A');
    await view.names().dblclick();
    await expect(page.locator('body')).toHaveText('content');
});

test('everything works at the URL without a slash at the end', async ({ view, folder, page }) => {
    await folder.write('a: b.txt', 'content');
    await folder.create('sub');
    await view.open();
    await page.goto(view.url.slice(0, -1));
    await view.addFolder('new');
    await expect(view.names()).toHaveCount(3);
    await view.search.fill('a:');
    await expect(view.names()).toHaveText(['a: b.txt']);
    await page.locator('#list thead').getByRole('link', { name: 'File Name' }).click();
    await view.search.fill('');
    await expect(view.names()).toHaveText(['new/', 'sub/', 'a: b.txt']);
    await view.names().last().dblclick();
    await expect(page.locator('body')).toHaveText('content');
});

test('a name that does not fit is shown under the mouse', async ({ view, folder }) => {
    await folder.write('a #1?.txt');
    await folder.create('b');
    await view.open('?C=N&O=A');
    for (const name of ['a #1?.txt', 'b']) {
        const link = view.row(name).locator('a');
        await link.hover();
        await expect(link).toHaveAttribute('title', name);
    }
});

test('rows appear only after a while if the script does not come', async ({ view, folder, page }) => {
    await folder.write('a', 'x', new Date('2026-01-04T18:30:00Z'));
    await page.route(({ pathname }) => pathname.endsWith('.js'), (route) => route.abort());
    await page.goto(view.url);
    const body = page.locator('#list tbody');
    await expect(body).toHaveCSS('opacity', '0');
    await expect(body).toHaveCSS('opacity', '1');
    await expect(view.date('a')).toHaveText('2026-01-04 18:30:00Z');
});

test.describe('a long list', () => {
    const COUNT = 2000;
    /** In bytes. Some of the list, which is compressed: with zstd it has 7 kB, and with gzip 12 kB. */
    const PART = 5000;
    const name = (it: number) => `file ${`${it}`.padStart(4, '0')}`;
    const all = Array.from({ length: COUNT }, (_, it) => name(it));

    test.beforeEach(async ({ folder }) => {
        await Promise.all(all.map((it) => folder.write(it)));
    });

    test('is shown in order while the rest is still on its way', async ({ slowView: view, slowServer, page }) => {
        slowServer.stopPages(PART);
        await page.goto(`${view.url}?C=N&O=A`, { waitUntil: 'commit' });
        const shown = page.locator('#list tbody:not([hidden]) tr:not(.parent)');
        await expect.poll(() => shown.count()).toBeGreaterThan(100);
        const names = await shown.locator('a').allTextContents();
        expect(names.length).toBeLessThan(COUNT);
        expect(names).toEqual([...names].sort());
        await expect(shown.first()).toBeVisible();
        await shown.first().click(); // everything works already
        await expect(view.selected()).toHaveText([names[0]]);

        slowServer.resumePages();
        await expect.poll(() => view.names().allTextContents()).toEqual(all);
        await expect(view.selected()).toHaveText([names[0]]);
        await expect(page.locator('#list tbody')).toHaveCount(1);
    });

    test('is completed if the connection is lost', async ({ slowView: view, slowServer, page }) => {
        slowServer.stopPages(PART);
        await page.goto(`${view.url}?C=N&O=A`, { waitUntil: 'commit' });
        await expect.poll(() => view.rows.count()).toBeGreaterThan(100);
        expect(await view.rows.count()).toBeLessThan(COUNT);
        slowServer.disconnect();
        slowServer.resumePages();
        // Chromium does not tell the script about it, which then waits for a while.
        await expect.poll(() => view.names().allTextContents(), { timeout: 20_000 }).toEqual(all);
        await expect(view.status).toBeHidden();
    });
});

test('a click on a column sorts the list without loading it again', async ({ view, folder, page }) => {
    await folder.write('b', 'x', new Date('2026-01-01'));
    await folder.write('A', 'xyz', new Date('2026-01-02'));
    await folder.write('c', 'xy', new Date('2026-01-03'));
    await folder.write('d/e');
    await view.open();
    await expect(view.names()).toHaveText(['d/', 'c', 'A', 'b']);
    const requests = view.requests();
    const head = page.locator('#list thead');
    const orders = { 'File Name': ['A', 'b', 'c'], 'File Size': ['b', 'c', 'A'], Date: ['b', 'A', 'c'] };
    for (const [column, up] of Object.entries(orders)) {
        const link = head.getByRole('link', { name: column });
        await link.click();
        await expect(view.names()).toHaveText(['d/', ...up]);
        await link.locator('xpath=following-sibling::a').click();
        await expect(view.names()).toHaveText(['d/', ...[...up].reverse()]);
    }
    expect(requests).toEqual([]);
    await view.names().first().dblclick();
    await expect(view.names()).toHaveText(['e']);
    expect(new URL(page.url()).search).toBe('?C=M&O=D');
});

test('the page for browsers without JavaScript leads back to the other one', async ({ view, folder, page }) => {
    await folder.write('a');
    await page.goto(`${view.url}?C=N&O=A&action=sorted`);
    await expect(page).toHaveURL(`${view.url}?C=N&O=A`);
    await expect(view.names()).toHaveText(['a']);
});

test.describe('without JavaScript', () => {
    test.use({ javaScriptEnabled: false });

    test('the page only shows the folder', async ({ view, folder, page }) => {
        await folder.write('file.txt');
        await page.goto(view.url);
        await page.waitForURL(/action=sorted/);
        await expect(view.names()).toHaveText(['file.txt']);
        await expect(page.getByRole('button')).toHaveCount(0);
        await expect(view.search).toHaveCount(0);
        await view.names().click(); // which opens it at once
        await expect(page).toHaveURL(/\/file\.txt$/);
    });

    test('there are pictures and times too', async ({ view, folder, page }) => {
        const date = new Date('2026-01-04T18:30:00Z');
        for (const name of ['a: b.PDF', 'c.zip', 'd.zip/x', 'e']) await folder.write(name, 'x', date);
        for (const query of ['', '?C=N&O=A']) { // which is in the URLs of folders too
            await page.goto(view.url + query);
            await page.waitForURL(/action=sorted/);
            const pictures = { 'a: b.PDF': 'document', 'c.zip': 'archive', 'd.zip': 'folder', e: 'file' };
            for (const [name, picture] of Object.entries(pictures)) {
                const image = await view.row(name).locator('a')
                    .evaluate((it) => getComputedStyle(it, '::before').backgroundImage);
                const file = await readFile(join(import.meta.dirname, `../src/images/${picture}.webp`), 'base64');
                expect(image).toBe(`url("data:image/webp;base64,${file}")`);
            }
        }
        await expect(view.date('e')).toHaveText('2026-01-04 18:30Z');
    });
});
