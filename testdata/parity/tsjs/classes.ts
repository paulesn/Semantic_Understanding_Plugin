import { Component, HostListener, Inject, Input } from './framework';

/**
 * Shows the current user.
 *
 * Updates whenever the session changes.
 */
@Component({
    selector: 'user-card',
    template: '<b>{{ name }}</b>',
})
export class UserCardComponent extends BaseCard<User> implements OnInit, OnDestroy {
    static instances = 0;
    @Input() name = '';

    // Keeps the handler bound to this instance
    private onResize = (event: UIEvent) => {
        this.width = event.detail;
    };

    static {
        UserCardComponent.instances = 0;
        registerCard(UserCardComponent);
    }

    constructor(
        private readonly session: Session,
        @Inject(LOGGER) private readonly logger: Logger, // for debugging
    ) {
        super();
    }

    /** Display name in upper case. */
    get title(): string {
        return this.name.toUpperCase();
    }

    set title(value: string) {
        this.name = value.toLowerCase();
    }

    @HostListener('window:keydown', ['$event'])
    @Debounced(100)
    async onKey(event: KeyboardEvent): Promise<void> {
        await this.session.touch(event.key);
    }

    #refresh() {
        this.logger.debug('refresh');
    }

    protected abstract render(): void;

    @HostListener('click') onClick() { this.#refresh(); }
}

abstract class BaseCard<T> {
    protected value?: T;
}

export const Timestamped = (Base: Constructor) =>
    class extends Base {
        createdAt = Date.now();
    };

const Registry = class {
    entries = new Map();
};

export default class extends BaseCard<string> {
    width = 0;
}
