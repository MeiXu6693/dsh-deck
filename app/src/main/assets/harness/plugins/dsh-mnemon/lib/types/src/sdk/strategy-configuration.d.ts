import type { MemoryInstallContribution } from './service.ts';
import type { MemoryJsonValue, MemoryPluginLocalizedText, MemoryStrategyConfigurationField, MemoryStrategyConfigurationFieldOption } from '../core/contracts/index.ts';
export type MemoryLocalizedText = MemoryPluginLocalizedText;
export type { MemoryStrategyConfigurationField, MemoryStrategyConfigurationFieldOption };
export interface MemoryStrategyConfiguration {
    apiVersion: 'dsh-mnemon/strategy-configuration/v1';
    kind: 'strategy' | 'strategy-extension';
    typeId: string;
    label: MemoryLocalizedText;
    description: MemoryLocalizedText;
    fields: readonly MemoryStrategyConfigurationField[];
    create(config: Record<string, MemoryJsonValue>): MemoryInstallContribution;
}
export declare function defineMemoryStrategyConfiguration(value: Omit<MemoryStrategyConfiguration, 'apiVersion'>): MemoryStrategyConfiguration;
export declare function readMemoryStrategyConfiguration(value: MemoryStrategyConfiguration): MemoryStrategyConfiguration;
export declare function memoryStrategyConfigurationValues(definition: MemoryStrategyConfiguration, input: unknown): Record<string, MemoryJsonValue>;
