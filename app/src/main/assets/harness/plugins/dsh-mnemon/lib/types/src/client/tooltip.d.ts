import { type FocusEvent, type JSX, type MouseEvent, type ReactElement, type Ref } from 'react';
import { type TooltipSide } from '@deepseek-ai/dsh-client-ui-primitives';
export interface TooltipAnchorProps {
    'aria-describedby'?: string | undefined;
    ref?: Ref<HTMLElement> | undefined;
    onMouseEnter?: ((event: MouseEvent<HTMLElement>) => void) | undefined;
    onMouseLeave?: ((event: MouseEvent<HTMLElement>) => void) | undefined;
    onClick?: ((event: MouseEvent<HTMLElement>) => void) | undefined;
    onFocus?: ((event: FocusEvent<HTMLElement>) => void) | undefined;
    onBlur?: ((event: FocusEvent<HTMLElement>) => void) | undefined;
}
export interface MnemonTooltipProps {
    label?: string | undefined;
    side?: TooltipSide | undefined;
    align?: 'center' | 'end' | undefined;
    delayMs?: number | undefined;
    focusDelayMs?: number | undefined;
    disabled?: boolean | undefined;
    portal?: boolean | undefined;
    maxWidth?: number | undefined;
    onlyWhenClipped?: boolean | undefined;
    clippedSelector?: string | undefined;
    children: ReactElement<TooltipAnchorProps>;
}
export declare function MnemonTooltip(props: MnemonTooltipProps): JSX.Element;
