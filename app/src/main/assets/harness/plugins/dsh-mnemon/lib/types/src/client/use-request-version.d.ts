export declare function useRequestVersion(): {
    begin: () => number;
    isCurrent: (version: number) => boolean;
};
