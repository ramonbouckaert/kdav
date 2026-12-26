import { element } from './dom';

/** Shows a question with these buttons, and returns the text of the one that was chosen, or '' for Cancel. */
export function ask(question: string, buttons: string[], ...content: Node[]): Promise<string> {
    const cancel = element('button', { value: '', textContent: 'Cancel', formNoValidate: true, autofocus: true });
    const form = element(
        'form',
        { method: 'dialog' },
        element('p', { textContent: question }),
        ...content,
        element('menu', {}, ...buttons.map((text) => element('button', { value: text, textContent: text })), cancel),
    );
    const dialog = element('dialog', {}, form);
    document.body.append(dialog);
    return new Promise((resolve) => {
        dialog.addEventListener('close', () => {
            dialog.remove();
            resolve(dialog.returnValue);
        });
        dialog.showModal();
    });
}

/** Asks for a name, and returns '' if there is none. What comes before the extension of [name] is selected. */
export async function askName(question: string, button: string, name = ''): Promise<string> {
    const input = element('input', { type: 'text', value: name, required: true, autofocus: true });
    input.oninvalid = (event) => {
        event.preventDefault(); // or the browser would show a message, and that of Firefox covers the buttons
        input.focus();
    };
    const answer = ask(question, [button], input);
    const dot = name.lastIndexOf('.');
    input.setSelectionRange(0, dot > 0 ? dot : name.length);
    return await answer === '' ? '' : input.value;
}
