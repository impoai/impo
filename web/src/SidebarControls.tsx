import { t } from "./i18n/runtime";
import type { MouseEvent, ReactNode } from "react";
import { ChevronLeft, Search, Settings2, SquarePen } from "lucide-react";
import { Button, HStack, TextInput } from "./ui";
import { DesktopUpdateNavButton } from "./Desktop";
import { SidebarIcon } from "./SidebarRows";

export function SidebarControls({
  collapsed,
  searching,
  settingsOpen,
  newTaskDisabled = false,
  onNewTask,
  onSearch,
  onSettings,
}: {
  collapsed: boolean;
  searching: boolean;
  settingsOpen: boolean;
  newTaskDisabled?: boolean;
  onNewTask: (event: MouseEvent<Element>) => void;
  onSearch: () => void;
  onSettings: () => void;
}) {
  if (collapsed)
    return (
      <div className="sidebar-bottom" data-collapsed>
        <DesktopUpdateNavButton iconOnly />
        {!newTaskDisabled && <SidebarIcon
          href="/app/tasks/new"
          label={t("chat.newTask")}
          icon={<SquarePen strokeWidth={1.75} />}
          onClick={onNewTask}
          testId="sidebar-new-task"
        />}
        <SidebarIcon
          label={t("tasks.searchTasks")}
          icon={<Search strokeWidth={1.75} />}
          onClick={onSearch}
          testId="sidebar-search-toggle"
        />
        <SidebarIcon
          label={t("app.settings")}
          icon={<Settings2 strokeWidth={1.75} />}
          selected={settingsOpen}
          onClick={onSettings}
          testId="sidebar-settings"
        />
      </div>
    );
  return (
    <div className="sidebar-bottom">
      <div className="sidebar-update">
        <DesktopUpdateNavButton />
      </div>
      <div className="sidebar-bottom-row">
        <Button
          label={t("chat.newTask")}
          variant="primary"
          icon={<SquarePen />}
          href={newTaskDisabled ? undefined : "/app/tasks/new"}
          isDisabled={newTaskDisabled}
          className="sidebar-new"
          data-testid="sidebar-new-task"
          onClick={onNewTask}
        />
        <HStack
          className="sidebar-capsule"
          role="group"
          aria-label={t("sidebarControls.sidebarTools")}
          gap={1}
          vAlign="center"
        >
          <Button
            label={t("tasks.searchTasks")}
            icon={<Search />}
            isIconOnly
            variant="ghost"
            aria-pressed={searching}
            data-testid="sidebar-search-toggle"
            onClick={onSearch}
          />
          <Button
            label={t("app.settings")}
            icon={<Settings2 />}
            isIconOnly
            variant="ghost"
            aria-current={settingsOpen ? "page" : undefined}
            data-testid="sidebar-settings"
            onClick={onSettings}
          />
        </HStack>
      </div>
    </div>
  );
}

export function SidebarSearch({
  value,
  onChange,
  onClose,
}: {
  value: string;
  onChange: (value: string) => void;
  onClose: () => void;
}) {
  return (
    <HStack className="sidebar-search" gap={2} vAlign="center">
      <TextInput
        label={t("tasks.searchTasks")}
        isLabelHidden
        placeholder={t("tasks.searchTasks")}
        value={value}
        onChange={onChange}
        startIcon={<Search />}
        hasClear
        hasAutoFocus
        width="100%"
        data-testid="sidebar-search-field"
        onKeyDown={(event) => {
          if (event.key !== "Escape") return;
          event.preventDefault();
          event.stopPropagation();
          onClose();
        }}
      />
      <Button
        label={t("settings.cancel")}
        variant="ghost"
        data-testid="sidebar-search-cancel"
        onClick={onClose}
      />
    </HStack>
  );
}

export function SidebarMoreHeading({
  onBack,
  end,
}: {
  onBack: () => void;
  end?: ReactNode;
}) {
  return (
    <HStack className="sidebar-more-heading" gap={1} vAlign="center">
      <Button
        label={t("ui.back")}
        icon={<ChevronLeft />}
        isIconOnly
        variant="ghost"
        data-testid="sidebar-more-back"
        onClick={onBack}
      />
      <h2 className="sidebar-more-title">{t("app.more")}</h2>
      {end && <span className="sidebar-heading-end">{end}</span>}
    </HStack>
  );
}
