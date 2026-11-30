export type MemoryToolPage = 'status' | `${string}/${string}`;
export interface MemoryToolEntry {
    readonly sourceTypeId?: string;
    readonly operation?: string;
    readonly kind: 'read' | 'inspect' | 'write';
    readonly page?: MemoryToolPage;
    readonly label: `turnTail.tool.${string}`;
}
export declare const MEMORY_TOOLS: {
    readonly mnemon_view_route: {
        readonly kind: "read";
        readonly label: "turnTail.tool.viewRoute";
    };
    readonly mnemon_view_action: {
        readonly kind: "write";
        readonly label: "turnTail.tool.viewAction";
    };
    readonly mnemon_memory_bodies: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "inspect";
        readonly kind: "inspect";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.spaces";
    };
    readonly mnemon_recall: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "recall";
        readonly kind: "read";
        readonly page: "memory-spaces/explore";
        readonly label: "turnTail.tool.recall";
    };
    readonly mnemon_related: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "related";
        readonly kind: "read";
        readonly page: "memory-spaces/explore";
        readonly label: "turnTail.tool.related";
    };
    readonly mnemon_status: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "inspect";
        readonly kind: "inspect";
        readonly page: "status";
        readonly label: "turnTail.tool.status";
    };
    readonly mnemon_document_search: {
        readonly sourceTypeId: "documents";
        readonly operation: "search";
        readonly kind: "read";
        readonly page: "documents/library";
        readonly label: "turnTail.tool.documentSearch";
    };
    readonly mnemon_document_create: {
        readonly sourceTypeId: "documents";
        readonly operation: "create";
        readonly kind: "write";
        readonly page: "documents/library";
        readonly label: "turnTail.tool.documentCreate";
    };
    readonly mnemon_document_manage: {
        readonly sourceTypeId: "documents";
        readonly operation: "manage";
        readonly kind: "write";
        readonly page: "documents/library";
        readonly label: "turnTail.tool.documentManage";
    };
    readonly mnemon_runtime_memory: {
        readonly sourceTypeId: "runtime";
        readonly operation: "mutate";
        readonly kind: "write";
        readonly page: "runtime/entries";
        readonly label: "turnTail.tool.runtime";
    };
    readonly mnemon_remember: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "remember";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.remember";
    };
    readonly mnemon_link: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "link";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.link";
    };
    readonly mnemon_forget: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "forget";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.forget";
    };
    readonly mnemon_memory_body_create: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "manage-spaces";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.spaceCreate";
    };
    readonly mnemon_memory_body_update: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "manage-spaces";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.spaceUpdate";
    };
    readonly mnemon_memory_body_merge: {
        readonly sourceTypeId: "memory-spaces";
        readonly operation: "manage-spaces";
        readonly kind: "write";
        readonly page: "memory-spaces/spaces";
        readonly label: "turnTail.tool.spaceMerge";
    };
};
export type MemoryToolName = keyof typeof MEMORY_TOOLS;
export type MemoryToolLabel = (typeof MEMORY_TOOLS)[MemoryToolName]['label'];
export declare function memoryTool(name: string): (MemoryToolEntry & {
    readonly label: MemoryToolLabel;
}) | undefined;
export declare function memoryTools(): Array<[MemoryToolName, MemoryToolEntry]>;
