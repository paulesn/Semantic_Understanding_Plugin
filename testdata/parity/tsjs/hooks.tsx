import React, { forwardRef, memo, useCallback, useEffect, useMemo, useState } from 'react';

interface Props {
    userId: string;
    onSelect(id: string): void;
}

/** Profile of a single user. */
export const Profile = memo(function Profile({ userId, onSelect }: Props) {
    const [user, setUser] = useState<User | null>(null);

    // Load the user whenever the id changes
    useEffect(() => {
        const controller = new AbortController();
        fetchUser(userId, controller.signal).then(setUser);
        return () => {
            controller.abort();
        };
    }, [userId]);

    useEffect(() => {
        document.title = user?.name ?? 'Loading';
    });

    React.useLayoutEffect(() => {
        restoreScroll();
    }, []);

    const badges = useMemo(
        () => computeBadges(user),
        [user, user?.roles, onSelect, settings.theme],
    );

    const handleClick = useCallback(async () => {
        onSelect(userId);
    }, [onSelect, userId]);

    const { width } = useResizeObserver((entry) => {
        console.log(entry.contentRect);
    }, dependencies);

    useCallback(() => {
        track(userId);
    }, dependencies);

    const [form, dispatch] = useReducer((state, action) => {
        return { ...state, ...action };
    }, []);

    return (
        <section onClick={handleClick} data-width={width}>
            {/* @step: Badge list */}
            {/* One badge per role */}
            {badges.map((badge) => (
                <Badge key={badge.id} {...badge} />
            ))}
            {/* @end */}

            {/* Only admins may edit */}
            {user && user.isAdmin && (
                <button
                    type="button"
                    onClick={() => {
                        dispatch({ type: 'edit', form });
                    }}
                >
                    Edit profile
                </button>
            )}
        </section>
    );
});

export const TextField = forwardRef<HTMLInputElement, FieldProps>((props, ref) => {
    return <input ref={ref} {...props} />;
});

export default memo(TextField);
