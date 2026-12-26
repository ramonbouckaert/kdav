/* The parts of the page. The script starts while the server is still sending the list, so this waits for the start. */

const parameters = new URLSearchParams(location.search);
if (parameters.get('action') === 'sorted') { // the page for browsers without JavaScript, whose URL somebody has shared
    parameters.delete('action');
    location.replace(`${location.pathname}?${parameters}`);
}

await new Promise<void>((resolve) => {
    const check = () => {
        if (document.querySelector('#list tbody') === null) return;
        observer.disconnect();
        resolve();
    };
    const observer = new MutationObserver(check);
    observer.observe(document, { childList: true, subtree: true });
    check();
});

export const header = document.querySelector('h1')!;
export const table = document.querySelector<HTMLTableElement>('#list')!;

/** Where the browser puts the rows when they arrive, in any order. Nobody sees them there. */
export const arrivals = table.tBodies[0];

/** Where people see them. */
export const list = table.createTBody();
arrivals.hidden = true;
table.classList.add('scripted');
