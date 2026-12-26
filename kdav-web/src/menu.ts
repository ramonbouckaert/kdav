/* The menu that opens instead of the browser's own. */

import { element } from './dom';

export interface MenuItem {
    name: string;
    /** What does the same without the menu, in lower case. */
    keys?: string[];
    run: () => unknown;
}

/** The menu that is open, if there is one. */
let current: { menu: HTMLElement; close: () => void } | null = null;

/** Closes the menu unless [target] is in it, and says whether it did. */
export function closeMenuOutside(target: Element): boolean {
    if (current === null || current.menu.contains(target)) return false;
    current.close();
    return true;
}

/**
 * Shows a menu with a line between these groups, and with a corner at this position in the window. It closes when the
 * keyboard focus leaves it, which a click somewhere else or going to another window causes too.
 */
export function showMenu(groups: MenuItem[][], x: number, y: number, isFromKeyboard: boolean) {
    current?.close();
    const focused = document.activeElement as HTMLElement | null;
    const whileOpen = new AbortController();
    const { signal } = whileOpen;

    const close = () => {
        if (signal.aborted) return;
        whileOpen.abort(); // first, because the focus leaves the menu again when that is removed
        current = null;
        if (menu.contains(document.activeElement)) focused?.focus({ preventScroll: true });
        menu.remove();
    };
    const buttons = groups.map((group) => group.map(({ name, run }) => element('button', {
        type: 'button',
        role: 'menuitem',
        tabIndex: -1,
        textContent: name,
        onpointerenter: ({ currentTarget }) => (currentTarget as HTMLElement).focus(), // so that only one is marked
        onclick: () => {
            close(); // first, so that a question that this opens gives the focus back to the right element
            run();
        },
    })));
    const menu = element(
        'div',
        { id: 'menu', role: 'menu', tabIndex: -1, onpointerleave: () => menu.focus() },
        ...buttons.flatMap((group, index) => index === 0 ? group : [element('hr'), ...group]),
    );
    const items = buttons.flat();

    const keys: Record<string, () => void> = {
        ArrowDown: () => items[(items.indexOf(document.activeElement as HTMLButtonElement) + 1) % items.length].focus(),
        ArrowUp: () => items.at(Math.max(items.indexOf(document.activeElement as HTMLButtonElement), 0) - 1)!.focus(),
        Home: () => items[0].focus(),
        End: () => items.at(-1)!.focus(),
        Escape: close,
        Tab: close,
    };
    menu.addEventListener('keydown', (event) => {
        if (!Object.hasOwn(keys, event.key)) return;
        event.preventDefault();
        keys[event.key]();
    });
    menu.addEventListener('focusout', ({ relatedTarget }) => {
        if (!menu.contains(relatedTarget as Node | null)) close();
    }, { signal });
    for (const type of ['scroll', 'resize']) addEventListener(type, close, { signal });

    document.body.append(menu);
    current = { menu, close };
    // Where there is not enough room, it opens to the other side.
    const { clientWidth, clientHeight } = document.documentElement;
    const { width, height } = menu.getBoundingClientRect();
    menu.style.left = `${x + width > clientWidth ? Math.max(x - width, 0) : x}px`;
    menu.style.top = `${y + height > clientHeight ? Math.max(y - height, 0) : y}px`;
    (isFromKeyboard ? items[0] : menu).focus({ preventScroll: true });
}
