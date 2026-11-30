export declare const MNEMON_LOCALE_IDS: readonly ["en", "zh", "ja", "es", "fr", "de", "ru", "pt"];
export type MnemonLocaleId = typeof MNEMON_LOCALE_IDS[number];
export type LocalePreference = string | readonly string[];
export interface LocaleSelection {
    active: string;
    locales: readonly {
        id: string;
        fallback?: string;
    }[];
}
export declare function isMnemonLocaleId(value: string): value is MnemonLocaleId;
export declare function matchMnemonLocale(language: string): MnemonLocaleId | undefined;
export declare function resolveMnemonLocale(preference: LocalePreference): MnemonLocaleId;
export declare function localeFallbackChain(snapshot: LocaleSelection): readonly string[];
export type LocalizedTextInput = string | {
    readonly en?: string;
    readonly 'zh-CN'?: string;
    readonly zh?: string;
    readonly ja?: string;
    readonly es?: string;
    readonly fr?: string;
    readonly de?: string;
    readonly ru?: string;
    readonly pt?: string;
} | Readonly<Record<string, string | undefined>>;
export declare function pickLocalizedText(value: LocalizedTextInput | null | undefined, preference: LocalePreference): string;
