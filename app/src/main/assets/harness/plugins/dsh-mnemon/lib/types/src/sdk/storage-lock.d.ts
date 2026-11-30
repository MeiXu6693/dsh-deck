export declare function withMemoryStorageLock<T>(directory: string, operation: () => T | Promise<T>): Promise<T>;
