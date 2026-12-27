import type { Folder } from './support/folder';
import { expect, test } from './support/test';

const lockInfo = '<lockinfo xmlns="DAV:"><lockscope><exclusive/></lockscope><locktype><write/></locktype></lockinfo>';

/** Locks something as another client would. */
async function lock(url: string) {
    const response = await fetch(url, { method: 'LOCK', headers: { 'Content-Type': 'text/xml' }, body: lockInfo });
    expect(response.status).toBe(200);
}

const forbidChanges = (folder: Folder) => folder.chmod(0o555);

test.describe('kdav refuses', () => {
    test('a name that is taken', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await view.addFolder('a');
        await expect(view.failures).toHaveText(['a There is something with this name already.']);
        expect(await folder.content()).toEqual(['a']);
    });

    test('a name with a slash', async ({ view, folder }) => {
        await folder.create('a');
        await view.open();
        await view.addFolder('a/b');
        await expect(view.failures).toHaveText(['a/b The server does not accept this name.']);
        expect(await folder.content()).toEqual(['a/']);
    });

    test('a name that is too long', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        const longest = 'x'.repeat(255);
        await view.addFolder(longest);
        await expect(view.row(longest)).toBeVisible();
        const reason = 'The name is too long.';
        for (const name of ['x'.repeat(256), 'ü'.repeat(128)]) { // which has as many bytes
            await view.addFolder(name);
            await expect(view.failures).toHaveText([`${name} ${reason}`]);
            await view.rename('a', name);
            await expect(view.failures).toHaveText([`a ${reason}`]);
            await view.picker.setInputFiles({ name, mimeType: '', buffer: Buffer.from('') });
            await expect(view.failures).toHaveText([`${name} ${reason}`]);
        }
        expect(await folder.content()).toEqual(['a', `${longest}/`]);
    });

    test('changes in a folder that has become read-only', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await forbidChanges(folder);
        const refused = 'You are not allowed to do this.';
        await view.addFolder('new');
        await expect(view.failures).toHaveText([`new ${refused}`]);
        // It is shown after the first one, so that is where to look for it.
        await view.page.reload();
        await expect(view.rows).toHaveCount(1);
        await view.openMenu('a');
        await expect(view.menuItems).toHaveText(['Download']);
        expect(await folder.content()).toEqual(['a']);
    });

    test('to change what is locked', async ({ view, folder }) => {
        await folder.write('a');
        await view.open();
        await lock(`${view.url}a`);
        await view.remove('a');
        await expect(view.failures).toHaveText(['a Somebody has locked it.']);
        await view.rename('a', 'b');
        await expect(view.failures).toHaveText(['a Somebody has locked it.']);
        expect(await folder.content()).toEqual(['a']);
    });

    test('to delete a part of a folder', async ({ view, folder }) => {
        await folder.write('a/locked');
        await folder.write('a/other');
        await view.open();
        await lock(`${view.url}a/locked`);
        await view.remove('a');
        await expect(view.failures).toHaveText(['a Only a part of it could be changed.']);
        await expect(view.names()).toHaveText(['a/']);
        expect(await folder.content()).toEqual(['a/', 'a/locked']);
    });
});

test('what somebody else has deleted is not in the list after that', async ({ view, folder }) => {
    await folder.write('a');
    await folder.write('b');
    await view.open();
    await view.setVisible(false); // or it would disappear at once
    await folder.delete('a');
    await view.remove('a');
    await expect(view.failures).toHaveText(['a It is not there any more.']);
    await expect(view.names()).toHaveText(['b']);
});

test('the folder itself can be gone', async ({ view, folder }) => {
    await folder.write('a');
    await view.open();
    await view.setVisible(false);
    await folder.delete();
    await view.addFolder('new');
    await expect(view.failures).toHaveText([
        'new The folder that it belongs in is not there any more.',
        'This folder It is not there any more.',
    ]);
    await expect(view.names()).toHaveText(['a']); // which is the last that anybody knows

    await folder.write('b');
    await view.setVisible(true);
    await expect(view.names()).toHaveText(['b']);
    // The other one is true again, but the new folder is still missing.
    await expect(view.failures).toHaveText(['new The folder that it belongs in is not there any more.']);
});

/** What an administrator, a proxy or a full disk can cause. */
const answers = {
    401: 'You are not logged in any more.',
    507: 'There is not enough space.',
    500: 'The server answered with the status 500.',
    502: 'The server answered with the status 502.',
};
for (const [status, reason] of Object.entries(answers)) {
    test(`the status ${status} has a reason that people understand`, async ({ view }) => {
        await view.open();
        await view.intercept('MKCOL', (route) => route.fulfill({ status: Number(status) }));
        await view.addFolder('new');
        await expect(view.failures).toHaveText([`new ${reason}`]);
    });
}

test('a lost connection is a failure', async ({ view, folder }) => {
    await folder.write('a');
    await view.open();
    await view.intercept('DELETE', (route) => route.abort());
    await view.remove('a');
    await expect(view.failures).toHaveText(['a The connection to the server was lost.']);
    await expect(view.names()).toHaveText(['a']);
});

test('failures stay until somebody closes them or makes another change', async ({ view, folder }) => {
    await folder.write('a');
    await view.open();
    await view.addFolder('a');
    await expect(view.failures).toHaveCount(1);
    await expect(view.status.getByRole('progressbar')).toBeHidden();
    await folder.write('b');
    await expect(view.names()).toHaveCount(2); // the list has changed, but the failure is still there
    await expect(view.failures).toHaveCount(1);
    await view.button('Close').click();
    await expect(view.status).toBeHidden();

    await view.addFolder('a');
    await expect(view.failures).toHaveText(/^a /);
    await view.addFolder('b');
    await expect(view.failures).toHaveText(/^b /);
    await view.addFolder('c');
    await expect(view.row('c')).toBeVisible();
    await expect(view.status).toBeHidden();
});

test('failures cover no row for good', async ({ view, folder, page }) => {
    for (let index = 0; index < 100; index++) await folder.write(`${index}`);
    await view.open('?C=N&O=A');
    const height = () => page.evaluate(() => document.documentElement.scrollHeight);
    const before = await height();
    await view.addFolder('0');
    await expect(view.failures).toHaveCount(1);
    const bottomOf = async (name: string) => {
        const { y, height } = (await view.row(name).boundingBox())!;
        return y + height;
    };
    const top = (await view.status.boundingBox())!.y;
    await expect.poll(height).toBeGreaterThan(before);
    await page.evaluate(() => scrollTo(0, document.documentElement.scrollHeight));
    expect(await bottomOf('99')).toBeLessThanOrEqual(top);

    await page.evaluate(() => scrollTo(0, 0));
    await page.locator('h1').click({ position: { x: 2, y: 2 } }); // away from the box, whose keys are its own
    await page.keyboard.press('ArrowUp'); // to the last one
    await expect(view.selected()).toHaveText(['99']);
    await expect.poll(() => bottomOf('99')).toBeLessThanOrEqual(top);

    await view.button('Close').click();
    await expect.poll(height).toBe(before);
});

test('names in questions and failures are not HTML', async ({ view, folder, page }) => {
    const name = '<img src=x onerror=document.title="hacked">';
    await folder.write(name);
    await view.open();
    await view.choose('Delete', name);
    await expect(view.dialog).toContainText(name);
    await view.answer('Cancel');
    await view.addFolder(name);
    await expect(view.failures).toContainText(name);
    await expect(page.locator('img')).toHaveCount(1);
    await expect(page).not.toHaveTitle('hacked');
});
