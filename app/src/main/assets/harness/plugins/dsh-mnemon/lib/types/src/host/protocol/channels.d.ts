import type { ConnectionHandle as DshClientConnectionHandle } from '@deepseek-ai/dsh-client-connection/client';
import type { MemoryJsonPrimitive, MemoryJsonValue } from '../../core/contracts/index.ts';
export declare const MNEMON_READ_CHANNEL = "/dsh-mnemon-read";
export declare const MNEMON_ACTIVATION_CHANNEL = "/dsh-mnemon-activation";
export declare const MNEMON_WRITE_CHANNEL = "/dsh-mnemon-write";
export declare const MNEMON_PACK_CHANNEL = "/dsh-mnemon-pack";
export declare const MNEMON_SYNC_CHANNEL = "/dsh-mnemon-sync";
export declare const MNEMON_SYNC_TOKEN_ENV = "MNEMON_SYNC_GIT_TOKEN";
export declare const MNEMON_SYNC_DEFAULT_BRANCH = "mnemon-sync";
export declare const MNEMON_SYNC_DEFAULT_SUBDIR = "mnemon/";
export declare const MNEMON_SYNC_DEFAULT_AUTHOR_NAME = "dsh-mnemon sync";
export declare const MNEMON_SYNC_DEFAULT_AUTHOR_EMAIL = "mnemon@localhost";
export declare const MNEMON_SETTINGS_CHANNEL = "/dsh-mnemon-settings";
export declare const MNEMON_REVIEW_CHANNEL = "/dsh-mnemon-review";
export declare const MNEMON_REMOTE_CHANNEL = "/api";
export declare const MNEMON_REMOTE_NAMESPACE = "dshMnemon";
export declare const MNEMON_REMOTE_READ_ENDPOINT = "dshMnemon/read";
export declare const MNEMON_REMOTE_ACTIVATION_ENDPOINT = "dshMnemon/activation";
export declare const MNEMON_REMOTE_WRITE_ENDPOINT = "dshMnemon/write";
export declare const MNEMON_REMOTE_PACK_ENDPOINT = "dshMnemon/pack";
export declare const MNEMON_REMOTE_SYNC_ENDPOINT = "dshMnemon/sync";
export declare const MNEMON_REMOTE_SETTINGS_ENDPOINT = "dshMnemon/settings";
export declare const MNEMON_REMOTE_VIEW_ENDPOINT = "dshMnemon/view";
export declare const MNEMON_REMOTE_VIEW_WRITE_ENDPOINT = "dshMnemon/viewWrite";
export declare const MNEMON_REMOTE_REVIEW_ENDPOINT = "dshMnemon/review";
export declare const MNEMON_SETTINGS_NAMESPACE = "mnemon";
export declare const MNEMON_UI_SETTINGS_NAMESPACE = "mnemon-ui";
export declare const MNEMON_SKILLS_SETTINGS_NAMESPACE = "mnemon-skills";
export declare const MNEMON_RPC_ENDPOINTS: {
    readonly "/dsh-mnemon-read": readonly ["status", "status-summary", "memory-system", "versions", "task-agent-models", "runtime-memory", "documents", "document", "document-search", "graph", "bodies", "body-directory", "body-reconnect", "provider-services", "embedding-status", "list", "entities", "search", "agent-search", "related", "turn-activities", "turn-activity", "skill-activity", "assistant-message", "source-management-catalog", "source-management-read", "source-assistance"];
    readonly "/dsh-mnemon-activation": readonly ["body", "source-assistance"];
    readonly "/dsh-mnemon-write": readonly ["runtime-memory", "document", "supervise", "remember", "link", "forget", "body-create", "body-update", "body-delete", "body-merge", "body-metadata-maintain", "provider-service-update", "embedding-fill", "source-management-mutate", "source-assistance", "version-update"];
    readonly "/dsh-mnemon-pack": readonly ["target", "export", "inspect", "import"];
    readonly "/dsh-mnemon-sync": readonly ["status", "configure", "push", "preview", "backups", "diff", "pull", "github-status", "github-start", "github-poll", "github-cancel", "github-signout", "github-repositories", "github-create"];
    readonly "/dsh-mnemon-review": readonly ["view", "opinion", "decide", "reopen", "reconcile", "apply"];
    readonly "/dsh-mnemon-settings": readonly ["get", "mutate"];
    readonly "/dsh-mnemon-view": readonly ["dashboard", "preview", "inspect-plugin"];
    readonly "/dsh-mnemon-view-settings": readonly ["apply", "install-plugin"];
};
export type MnemonRpcChannel = keyof typeof MNEMON_RPC_ENDPOINTS;
export type MnemonRpcEndpoint<Channel extends MnemonRpcChannel = MnemonRpcChannel> = (typeof MNEMON_RPC_ENDPOINTS)[Channel][number];
export type JsonPrimitive = MemoryJsonPrimitive;
export type JsonValue = MemoryJsonValue;
export type RpcError = {
    code: 'bad-request';
    message: string;
    details: {
        issues: JsonValue[];
    };
} | {
    code: 'settings-rejected';
    message: string;
    details: {
        ns: string;
    };
} | {
    code: 'internal';
    message: string;
    details: Record<string, never> | {
        reason: string;
    };
};
export type RpcResult<T = JsonValue> = {
    ok: true;
    value: T;
} | {
    ok: false;
    error: RpcError;
};
export type ClientConnectionHandle = Pick<DshClientConnectionHandle, 'rpc' | 'isLoopback'>;
export interface ClientSettingsSnapshot<T> {
    status: 'loading' | 'ready' | 'unavailable';
    value?: T;
    base?: unknown;
    user?: unknown;
    revision?: number;
    writable: boolean;
    mode: 'host' | 'memory';
}
export interface ClientSettingsScope<T> {
    getSnapshot(): ClientSettingsSnapshot<T>;
    subscribe(listener: () => void): () => void;
    mutate(ops: SettingsOperation[]): Promise<void>;
}
export type SettingsOperation = {
    op: 'set';
    path: string[];
    value: unknown;
} | {
    op: 'unset';
    path: string[];
};
