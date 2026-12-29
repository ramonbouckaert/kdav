import { expect, test } from './support/test';

test.describe('searching', () => {
    test('finds things by name, anywhere beneath the folder', async ({ view, folder }) => {
        const date = new Date('2026-01-04T18:30:00Z');
        for (const name of ['report.txt', 'a/My Report.pdf', 'a/b/reports/x', 'other/y']) {
            await folder.write(name, 'x'.repeat(1500), date);
        }
        await view.open();
        const before = await view.row('report.txt').evaluate((it) => it.outerHTML);
        await view.search.fill('report');
        await expect(view.names()).toHaveCount(3);
        await expect(view.names().first()).toHaveText('reports/'); // folders come first
        await expect(view.row('reports').locator('.place')).toHaveText('a/b/');
        await expect(view.row('My Report.pdf').locator('.place')).toHaveText('a/');
        await expect(view.row('report.txt').locator('.place')).toHaveCount(0);
        await expect(view.size('My Report.pdf')).toHaveText('1.5 KiB');
        expect(await view.row('report.txt').evaluate((it) => it.outerHTML)).toBe(before); // the same as in the folder
        await expect(view.page.locator('#list tr.parent')).toHaveCount(0);
        await expect(view.note).toBeHidden();
        await expect(view.status).toBeHidden();
    });

    test('goes on while somebody types', async ({ view, folder, page }) => {
        for (const name of ['abc', 'abd', 'axx', 'zzz']) await folder.write(name);
        await view.open('?C=N&O=A');
        await view.search.click();
        for (const [key, names] of [['a', ['abc', 'abd', 'axx']], ['b', ['abc', 'abd']], ['c', ['abc']]] as const) {
            await page.keyboard.press(key);
            await expect(view.names()).toHaveText(names);
        }
        for (const names of [['abc', 'abd'], ['abc', 'abd', 'axx']]) {
            await page.keyboard.press('Backspace'); // which must not delete anything else
            await expect(view.names()).toHaveText(names);
        }
        await expect(view.search).toBeFocused();
        await page.keyboard.press('Backspace');
        await expect(view.names()).toHaveCount(4);
        await expect(view.dialog).toHaveCount(0);
    });

    test('sends one request for what is typed at once, and shows only the last answer', async ({
        view, folder, page,
    }) => {
        for (const name of ['abc', 'abd']) await folder.write(name);
        await view.open();
        const requests = view.requests('SEARCH');
        await view.search.pressSequentially('abc', { delay: 20 });
        await expect(view.names()).toHaveText(['abc']);
        expect(requests).toHaveLength(1);
        const release = await view.hold('SEARCH');
        await view.search.fill('abd');
        await expect.poll(() => requests.length).toBe(2);
        await view.search.fill('ab');
        await expect.poll(() => requests.length).toBe(3); // without waiting for the other
        release();
        await expect(view.names()).toHaveCount(2);
        await page.waitForTimeout(300);
        await expect(view.names()).toHaveCount(2);
        await expect(view.status).toBeHidden();
    });

    test('finds names that have all of the words', async ({ view, folder }) => {
        for (const name of ['Holiday Photos 2026', 'photos', '2026']) await folder.create(name);
        await view.open();
        for (const words of ['  2026  photo ', '2026\tphoto']) { // a tab can be pasted
            await view.search.fill(words);
            await expect(view.names()).toHaveText(['Holiday Photos 2026/']);
            await view.search.fill('');
            await expect(view.names()).toHaveCount(3);
        }
    });

    test('takes every character as it is', async ({ view, folder }) => {
        const names = ['100%', 'a_b', 'back\\slash', '<b>&amp;', ']]>', 'ünï 日本 🎉', "it's \"x\"", 'a#b?c'];
        for (const name of names) await folder.write(`folder/${name}`, name);
        await folder.write('folder/1000');
        await folder.write('folder/aXb');
        await view.open();
        for (const name of names) {
            await view.search.fill(name);
            await expect(view.names()).toHaveText([name]);
        }
        await view.search.fill('ÜNÏ');
        await expect(view.names()).toHaveText(['ünï 日本 🎉']);
        await view.search.fill('100\u0001%'); // which XML cannot have
        await expect(view.names()).toHaveText(['100%']);
        await expect(view.status).toBeHidden();
    });

    test('says if there is nothing', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await view.search.fill('<b>x');
        await expect(view.note).toHaveText('Nothing here has “<b>x” in its name.');
        await expect(view.rows).toHaveCount(0);
        await view.search.fill('a');
        await expect(view.names()).toHaveText(['a']);
        await expect(view.note).toBeHidden();
    });

    test('does not find the folder itself', async ({ view, folder }) => {
        await folder.write('50 of');
        await view.open();
        await view.search.fill('50 of'); // which are in the name of the folder too
        await expect(view.names()).toHaveText(['50 of']);
    });

    test('says if there is too much', async ({ view, folder }) => {
        await Promise.all(Array.from({ length: 1001 }, (_, it) => folder.write(`many/x${it}`)));
        await view.open();
        await view.search.fill('x');
        await expect(view.note).toHaveText('There are more than these 200. Show more');
        await expect(view.rows).toHaveCount(200);
        await view.button('Show more').click();
        await expect(view.note).toHaveText('There are more than these 1000.');
        await expect(view.rows).toHaveCount(1000);
        await folder.delete('many/x0');
        await view.search.fill('x ');
        await view.search.fill('many');
        await expect(view.names()).toHaveText(['many/']);
        await view.search.fill('x');
        await expect(view.rows).toHaveCount(200); // few again
        await view.button('Show more').click();
        await expect(view.rows).toHaveCount(1000);
        await expect(view.note).toBeHidden();
    });

    test('does not ask the server for a part of what it has', async ({ view, folder, page }) => {
        const names = ['Report A', 'sub/report b', 'rest', 'Straße r', 'x'];
        for (const [index, name] of names.entries()) {
            await folder.write(name, 'x', new Date(Date.UTC(2026, 0, 9 - index)));
        }
        await view.open();
        const requests = view.requests('SEARCH');
        const found = {
            r: ['Report A', 'report b', 'rest', 'Straße r'],
            re: ['Report A', 'report b', 'rest'],
            'REP': ['Report A', 'report b'],
            'rep b': ['report b'],
            'r strasse': ['Straße r'],
            'r nothing': [],
        };
        for (const [text, names] of Object.entries(found)) {
            await view.search.fill(text);
            await expect(view.names()).toHaveText(names);
            if (names.length === 0) await expect(view.note).toHaveText(`Nothing here has “${text}” in its name.`);
            else await expect(view.note).toBeHidden();
        }
        expect(requests).toHaveLength(1);
        await expect(view.status).toBeHidden();

        await view.search.fill('x'); // which can be somewhere else
        await expect(view.names()).toHaveText(['x']);
        expect(requests).toHaveLength(2);
        await view.search.fill('r');
        await expect(view.names()).toHaveCount(4);
        await view.search.fill('re');
        await expect(view.names()).toHaveCount(3);
        await view.remove('rest'); // which must not come back from what it had
        await expect(view.names()).toHaveText(['Report A', 'report b']);
        await view.search.fill('res');
        await expect(view.note).toBeVisible();
        await expect(view.rows).toHaveCount(0);
        await page.clock.install();
        await page.clock.fastForward(60_000);
        const count = requests.length;
        await view.search.fill('rest');
        await expect.poll(() => requests.length).toBe(count + 1); // that was too long ago
    });

    test('asks the server if there was too much before', async ({ view, folder }) => {
        await Promise.all(Array.from({ length: 201 }, (_, it) => folder.write(`many/x${it}`)));
        await folder.write('old/x last', 'x', new Date('2020-01-01'));
        await view.open();
        await view.search.fill('x');
        await expect(view.rows).toHaveCount(200);
        await view.search.fill('x last');
        await expect(view.names()).toHaveText(['x last']);
    });

    test('says that it takes long', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        const release = await view.hold('SEARCH');
        await view.search.fill('a');
        await expect(view.note).toHaveText('Searching…');
        release();
        await expect(view.note).toBeHidden();
    });

    test('does not say that it goes on after it has failed', async ({ view, folder }) => {
        for (let it = 0; it < 201; it++) await folder.write(`x${it}`);
        await view.open();
        let isBroken = false;
        await view.intercept('SEARCH', async (route) => {
            if (!isBroken) return route.fallback();
            await expect(view.note).toHaveText('Searching…');
            await route.abort();
        });
        const isMore = 'There are more than these 200. Show more';
        await view.search.fill('x');
        await expect(view.note).toHaveText(isMore);
        isBroken = true;
        await view.button('Show more').click();
        await expect(view.failures).toHaveText(['The search The connection to the server was lost.']);
        await expect(view.note).toHaveText(isMore); // which is still true
        await view.button('Close').click();
        await view.button('Show more').click();
        await expect(view.failures).toHaveCount(1); // somebody has asked again, so they have to know
        await view.button('Close').click();
        await view.search.fill('a');
        await expect(view.failures).toHaveCount(1);
        await expect(view.note).toBeHidden();
    });

    test('says why it has failed until it works, or until nobody searches', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        let isBroken = true;
        await view.intercept('SEARCH', (route) => isBroken ? route.abort() : route.fallback());
        await view.search.fill('a');
        await expect(view.failures).toHaveCount(1);
        await view.search.fill('');
        await expect(view.status).toBeHidden();
        await view.search.fill('b');
        await expect(view.failures).toHaveCount(1);
        isBroken = false;
        await view.search.fill('a');
        await expect(view.names()).toHaveText(['a']);
        await expect(view.status).toBeHidden();
    });

    test('says once why it fails', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await view.intercept('SEARCH', (route) => route.abort());
        const requests = view.requests('SEARCH');
        for (const text of ['a', 'b']) {
            await view.search.fill(text);
            await expect(view.failures).toHaveText(['The search The connection to the server was lost.']);
        }
        await expect.poll(() => requests.length).toBe(2);
        await expect(view.failures).toHaveCount(1);
    });
});

test.describe('the results', () => {
    test('stay until somebody clears the search', async ({ view, folder, page }) => {
        await folder.write('a');
        await folder.write('b');
        await view.open('?C=N&O=A');
        const button = view.button('Clear the search');
        await expect(button).toBeHidden();
        for (const clear of [() => button.click(), () => page.keyboard.press('Escape')]) {
            await view.search.fill('a');
            await expect(view.names()).toHaveText(['a']);
            await clear();
            await expect(view.names()).toHaveText(['a', 'b']);
            await expect(page.locator('#list tr.parent')).toHaveCount(1);
            await expect(view.search).toHaveValue('');
            await expect(view.search).toBeFocused();
            await expect(button).toBeHidden();
        }
    });

    test('are still there after opening one and coming back', async ({ view, folder, page }) => {
        await folder.write('sub/found/inside');
        await folder.write('other');
        await view.open();
        await view.search.fill('found');
        await expect(view.names()).toHaveText(['found/']);
        await view.names().dblclick();
        await expect(view.names()).toHaveText(['inside']);
        await expect(view.search).toHaveValue('');
        await page.goBack();
        await expect(view.search).toHaveValue('found');
        await expect(view.names()).toHaveText(['found/']);
        await page.reload();
        await expect(view.names()).toHaveText(['found/']);
        await view.button('Clear the search').click();
        await expect(view.names()).toHaveCount(2);
        await page.reload();
        await expect(view.names()).toHaveCount(2);
        await expect(view.search).toHaveValue('');
    });

    test('are in the same order as the folder, and can be sorted', async ({ view, folder, page }) => {
        await folder.write('x/a1', '333', new Date('2026-01-02'));
        await folder.write('B1', '1', new Date('2026-01-03'));
        await folder.write('c1', '22', new Date('2026-01-01'));
        await folder.create('z1');
        await view.open();
        await view.search.fill('1');
        await expect(view.names()).toHaveText(['z1/', 'B1', 'a1', 'c1']);
        const head = page.locator('#list thead');
        for (const [name, names] of [
            ['File Name', ['a1', 'B1', 'c1']], ['File Size', ['B1', 'c1', 'a1']], ['Date', ['c1', 'a1', 'B1']],
        ] as const) {
            await head.getByRole('link', { name }).click();
            await expect(view.names()).toHaveText(['z1/', ...names]);
        }
        await head.getByRole('link', { name: '↓' }).first().click();
        await expect(view.names()).toHaveText(['z1/', 'c1', 'B1', 'a1']);
        await expect(view.search).toHaveValue('1');
        await view.button('Clear the search').click();
        await expect(view.names()).toHaveText(['z1/', 'x/', 'c1', 'B1']); // in this order too
        await view.names().first().dblclick();
        await expect(page).toHaveURL(/z1\/\?C=N&O=D$/);
    });

    test('follow what others do', async ({ view, folder }) => {
        await folder.write('a1');
        await view.open('?C=N&O=A');
        await view.search.fill('a');
        await expect(view.names()).toHaveText(['a1']);
        await folder.write('a2');
        await folder.write('b');
        await expect(view.names()).toHaveText(['a1', 'a2']);
    });

    test('are not loaded all the time while others change the folder', async ({ view, folder, page }) => {
        await folder.write('a1');
        await folder.write('b');
        await view.open('?C=N&O=A');
        await view.search.fill('a');
        await expect(view.names()).toHaveText(['a1']);
        const requests = view.requests('SEARCH');
        for (const name of ['a2', 'a3', 'a4']) {
            await folder.write(name);
            await page.waitForTimeout(1200); // so that each is a change of its own
        }
        expect(requests).toHaveLength(1);
        await expect(view.names()).toHaveText(['a1', 'a2', 'a3', 'a4'], { timeout: 12_000 }); // but in the end
        expect(requests).toHaveLength(2);
    });

    test('make way for the folder, which is followed at once', async ({ view, folder }) => {
        await folder.write('a1');
        await folder.write('c');
        await view.open('?C=N&O=A');
        await view.search.fill('a');
        await expect(view.names()).toHaveText(['a1']);
        await folder.write('a2');
        await expect(view.names()).toHaveText(['a1', 'a2']);
        await view.search.fill('');
        await folder.write('b');
        await expect(view.names()).toHaveText(['a1', 'a2', 'b', 'c']);
    });

    test('can be renamed, downloaded and deleted where they are', async ({ view, folder, page }) => {
        for (const name of ['sub/a.txt', 'sub/deep/a', 'sub/a dir/a.txt', 'a.txt']) await folder.write(name, name);
        await view.open();
        await view.search.fill('dir');
        await view.rename('a dir', 'new dir');
        await expect(view.names()).toHaveText(['new dir/']);
        expect(await folder.content()).toContain('sub/new dir/a.txt');

        await view.search.fill('deep');
        await expect(view.names()).toHaveText(['deep/']);
        await view.openMenu('deep');
        await expect(view.menuItems).toHaveText(['Rename', 'Delete']); // nothing for the folder of the page
        await page.keyboard.press('Escape');

        await view.search.fill('a.txt');
        await expect(view.names()).toHaveCount(3);
        const row = view.rows.filter({ hasText: 'new dir' });
        const download = page.waitForEvent('download');
        await row.click({ button: 'right' });
        await view.menuItems.filter({ hasText: 'Download' }).click();
        expect((await download).suggestedFilename()).toBe('a.txt');
        await row.click();
        await page.keyboard.press('Delete');
        await view.answer('Delete');
        await expect(view.names()).toHaveCount(2);
        expect(await folder.content()).toEqual(
            ['a.txt', 'sub/', 'sub/a.txt', 'sub/deep/', 'sub/deep/a', 'sub/new dir/'],
        );
    });

    test('can be deleted together with the folder that they are in', async ({ view, folder, page }) => {
        for (const name of ['x1/x2/x3', 'x10', 'other']) await folder.write(name);
        await view.open();
        await view.search.fill('x');
        await expect(view.names()).toHaveCount(4);
        const requests = view.requests('DELETE');
        await view.names().first().click();
        await page.keyboard.press('ControlOrMeta+a');
        await page.keyboard.press('Delete');
        await expect(view.dialog.locator('p')).toHaveText('Delete these 4 items, and everything in the folders?');
        await view.answer('Delete');
        await expect(view.names()).toHaveCount(0);
        await expect(view.status).toBeHidden(); // nothing was gone already
        expect(requests).toHaveLength(2);
        expect(await folder.content()).toEqual(['other']);
    });
});

test('the keyboard is for the box until it moves on to the results', async ({ view, folder, page }) => {
    for (const name of ['r1', 'r2']) await folder.write(name);
    await view.open('?C=N&O=A');
    await view.names().first().click();
    await view.search.click();
    await expect(view.selected()).toHaveText(['r1']);
    await page.keyboard.type('r');
    await expect(view.dialog).toHaveCount(0); // which it would open in the list
    await expect(view.search).toHaveValue('r');
    await page.keyboard.press('ControlOrMeta+a');
    await page.keyboard.press('Delete');
    await expect(view.search).toHaveValue('');
    await expect(view.dialog).toHaveCount(0);
    await page.keyboard.type('r2');
    await expect(view.names()).toHaveText(['r2']);
    await page.keyboard.press('ArrowDown');
    await expect(view.selected()).toHaveText(['r2']);
    await expect(view.names()).toBeFocused();
});
