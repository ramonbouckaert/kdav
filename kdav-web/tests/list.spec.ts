import { expect, test } from './support/test';

test.describe('times', () => {
    test.use({ timezoneId: 'Asia/Kolkata' });

    test('are those where the user is', async ({ view, folder }) => {
        await folder.write('midnight', '', new Date('2026-01-04T18:30:00Z'));
        await folder.write('afternoon', '', new Date('2025-07-15T10:05:59Z'));
        await view.open();
        await expect(view.row('midnight').locator('time')).toHaveText('05 Jan 2026 00:00');
        await expect(view.row('afternoon').locator('time')).toHaveText('15 Jul 2025 15:35');
    });

    test('are so after a change too', async ({ view, folder }) => {
        await view.open();
        await folder.write('new', '', new Date('2026-01-04T18:30:00Z'));
        await expect(view.row('new').locator('time')).toHaveText('05 Jan 2026 00:00');
    });
});

test('every row has buttons, but not that of the parent directory', async ({ view, folder, page }) => {
    await folder.write('file');
    await folder.create('folder');
    await view.open();
    for (const name of ['file', 'folder']) {
        await expect(view.row(name).getByRole('button')).toHaveText(['✎', '✕']);
        await expect(view.button(`Rename ${name}`)).toHaveAttribute('title', 'Rename');
        await expect(view.button(`Delete ${name}`)).toHaveAttribute('title', 'Delete');
    }
    const parent = page.locator('#list tr.parent');
    await expect(parent.getByRole('button')).toHaveCount(0);
    await expect(parent.locator('td')).toHaveCount(4);
    await expect(page.locator('#list thead th')).toHaveCount(4);
});

test('nothing is in the way before something happens', async ({ view }) => {
    await view.open();
    await expect(view.status).toBeHidden();
    await expect(view.dialog).toHaveCount(0);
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
    await view.names().click();
    await expect(view.names()).toHaveText(['a #1?.txt']);
    expect(new URL(page.url()).search).toBe('?C=N&O=A');
    await view.names().click();
    await expect(page.locator('body')).toHaveText('content');
});

test.describe('without JavaScript', () => {
    test.use({ javaScriptEnabled: false });

    test('the page only shows the folder', async ({ view, folder, page }) => {
        await folder.write('file');
        await page.goto(view.url);
        await expect(view.names()).toHaveText(['file']);
        await expect(page.getByRole('button')).toHaveCount(0);
    });
});
