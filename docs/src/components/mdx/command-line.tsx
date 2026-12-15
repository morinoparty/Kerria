import { Check, CircleAlert, CircleCheckBig, CircleX, HandHelping, type LucideIcon } from "lucide-react";

import type { Command, CommandStatus } from "@/types/command";

interface CommandLineProps {
    command: Command;
}

// ステータスごとの背景色・アイコン・アイコンの色
const statusStyles: Record<CommandStatus, { line: string; badge: string; Icon: LucideIcon }> = {
    stable: { line: "bg-green-500/50", badge: "text-green-800", Icon: CircleCheckBig },
    newly: { line: "bg-blue-500/50", badge: "text-blue-800", Icon: Check },
    beta: { line: "bg-orange-500/50", badge: "text-orange-800", Icon: CircleAlert },
    proposal: { line: "bg-gray-500/50", badge: "text-gray-700", Icon: HandHelping },
    deprecated: { line: "bg-red-500/50", badge: "text-red-800", Icon: CircleX },
};

/** コマンドと、そのエイリアス・ステータスを 1 行で表示する */
export const CommandLine = ({ command }: CommandLineProps) => {
    const { line, badge, Icon } = statusStyles[command.status];

    return (
        <div className={`flex items-center rounded-lg w-full h-[48px] text-black ${line}`}>
            <div className="flex items-center ml-8">
                <Icon className={`mr-4 ${badge}`} />
                <span className="text-black">{command.command}</span>
                {command.aliases.length > 0 && (
                    <span className="ml-4 text-black/60 text-sm">({command.aliases.join(", ")})</span>
                )}
            </div>
        </div>
    );
};
