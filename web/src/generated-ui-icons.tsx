import {
  CircleUserRound,
  Plus,
  ArrowLeft,
  ArrowRight,
  Paperclip,
  CalendarDays,
  Phone,
  Camera,
  Check,
  X,
  Trash2,
  Download,
  Pencil,
  Calendar,
  CircleAlert,
  FastForward,
  Heart,
  HeartOff,
  Folder,
  CircleHelp,
  House,
  Info,
  MapPin,
  Lock,
  LockOpen,
  Mail,
  Menu,
  EllipsisVertical,
  Ellipsis,
  BellOff,
  Bell,
  Pause,
  CreditCard,
  User,
  Image,
  Play,
  Printer,
  RefreshCw,
  Rewind,
  Search,
  Send,
  Settings,
  Share2,
  ShoppingCart,
  SkipForward,
  SkipBack,
  Star,
  StarHalf,
  StarOff,
  Square,
  Upload,
  Eye,
  EyeOff,
  Volume1,
  VolumeX,
  Volume2,
  TriangleAlert,
} from "lucide-react";
import type { LucideIcon } from "lucide-react";
import { object } from "../../contracts/generated-ui/catalog";

const icons: Record<string, LucideIcon> = {
  accountCircle: CircleUserRound,
  add: Plus,
  arrowBack: ArrowLeft,
  arrowForward: ArrowRight,
  attachFile: Paperclip,
  calendarToday: CalendarDays,
  call: Phone,
  camera: Camera,
  check: Check,
  close: X,
  delete: Trash2,
  download: Download,
  edit: Pencil,
  event: Calendar,
  error: CircleAlert,
  fastForward: FastForward,
  favorite: Heart,
  favoriteOff: HeartOff,
  folder: Folder,
  help: CircleHelp,
  home: House,
  info: Info,
  locationOn: MapPin,
  lock: Lock,
  lockOpen: LockOpen,
  mail: Mail,
  menu: Menu,
  moreVert: EllipsisVertical,
  moreHoriz: Ellipsis,
  notificationsOff: BellOff,
  notifications: Bell,
  pause: Pause,
  payment: CreditCard,
  person: User,
  phone: Phone,
  photo: Image,
  play: Play,
  print: Printer,
  refresh: RefreshCw,
  rewind: Rewind,
  search: Search,
  send: Send,
  settings: Settings,
  share: Share2,
  shoppingCart: ShoppingCart,
  skipNext: SkipForward,
  skipPrevious: SkipBack,
  star: Star,
  starHalf: StarHalf,
  starOff: StarOff,
  stop: Square,
  upload: Upload,
  visibility: Eye,
  visibilityOff: EyeOff,
  volumeDown: Volume1,
  volumeMute: VolumeX,
  volumeOff: VolumeX,
  volumeUp: Volume2,
  warning: TriangleAlert,
};
export function GeneratedIcon({
  name,
  label,
}: {
  name: unknown;
  label?: string;
}) {
  const Icon = typeof name === "string" ? icons[name] : undefined;
  if (Icon)
    return (
      <Icon
        aria-label={label}
        aria-hidden={!label}
        width="100%"
        height="100%"
      />
    );
  const path = object(name)?.svgPath;
  return typeof path === "string" ? (
    <svg
      viewBox="0 0 24 24"
      width="100%"
      height="100%"
      fill="currentColor"
      aria-label={label}
      aria-hidden={!label}
    >
      <path d={path} />
    </svg>
  ) : null;
}
