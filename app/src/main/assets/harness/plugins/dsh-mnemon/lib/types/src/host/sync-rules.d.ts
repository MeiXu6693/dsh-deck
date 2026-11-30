export declare const MNEMON_MACHINE_LABEL_MAX = 120;
export declare function syncBranchValid(name: string): boolean;
export declare function syncDirectoryParts(value: string): string[] | undefined;
export type MnemonSyncRepositoryProblem = 'format' | 'credentials';
export declare function syncRepositoryProblem(url: string, localPath: (path: string) => boolean): MnemonSyncRepositoryProblem | undefined;
export declare function portableAbsolutePath(path: string): boolean;
export declare function syncEmailValid(email: string): boolean;
export declare function machineLabelValid(label: string): boolean;
export declare function githubRepositoryNameValid(name: string): boolean;
