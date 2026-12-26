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

test('all files of the page are found', async ({ view, folder, page }) => {
    for (const extension of ['zip', 'png', 'mp4', 'mp3', 'html', 'pdf', 'exe', 'txt']) {
        await folder.write(`a.${extension}`);
    }
    await folder.create('folder');
    const statuses = new Map<string, number>();
    page.on('response', (it) => {
        if (it.url().includes('/.kdav-listing/')) statuses.set(it.url(), it.status());
    });
    await view.open();
    // A style, a script, the picture of the drive, and one for each kind of file.
    await expect.poll(() => statuses.size).toBe(12);
    expect([...statuses.values()].filter((it) => it !== 200)).toEqual([]);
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

test('times in UTC appear only if the script does not come', async ({ view, folder, page }) => {
    await folder.write('a', 'x', new Date('2026-01-04T18:30:00Z'));
    await page.route(({ pathname }) => pathname.endsWith('.js'), (route) => route.abort());
    await page.goto(view.url);
    await expect(view.date('a')).toHaveCSS('color', 'rgba(0, 0, 0, 0)');
    await expect(view.date('a')).toHaveCSS('color', 'rgb(0, 0, 0)');
    await expect(view.date('a')).toHaveText('2026-01-04 18:30Z');
});

test.describe('without JavaScript', () => {
    test.use({ javaScriptEnabled: false });

    test('the page only shows the folder', async ({ view, folder, page }) => {
        await folder.write('file.txt');
        await page.goto(view.url);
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
            const pictures = { 'a: b.PDF': 'document', 'c.zip': 'archive', 'd.zip': 'folder', e: 'file' };
            for (const [name, picture] of Object.entries(pictures)) {
                const image = await view.row(name).locator('a')
                    .evaluate((it) => getComputedStyle(it, '::before').backgroundImage);
                expect(image).toContain(`/${picture}-`);
            }
        }
        await expect(view.date('e')).toHaveText('2026-01-04 18:30Z');
        await expect(view.date('e')).toHaveCSS('color', 'rgb(0, 0, 0)');
    });
});
