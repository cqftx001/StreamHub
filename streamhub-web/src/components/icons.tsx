import type { ReactNode, SVGProps } from 'react';

function icon(content: ReactNode, filled = false) {
  return function Icon(props: SVGProps<SVGSVGElement>) {
    return (
      <svg viewBox="0 0 24 24" width="24" height="24" aria-hidden="true" strokeWidth="1.8" strokeLinecap="round"
           strokeLinejoin="round" fill={filled ? 'currentColor' : 'none'} stroke={filled ? 'none' : 'currentColor'}
           {...props}>
        {content}
      </svg>
    );
  };
}

export const HomeIcon = icon(<><rect x="4" y="3" width="16" height="18" rx="3" /><path d="M10 9v6l5-3z" /></>);
export const FollowingIcon = icon(<><circle cx="9" cy="8" r="3.500" /><path d="M2.500 20c.5-4 3-6 6.500-6s6 2 6.500 6M16 5a3.500 3.500 0 0 1 0 6.500M18 14.500c2 .8 3.200 2.600 3.500 5.500" /></>);
export const UploadIcon = icon(<path d="M12 16V4m0 0L7 9m5-5 5 5M4 16v3a1.500 1.500 0 0 0 1.500 1.500h13A1.500 1.500 0 0 0 20 19v-3" />);
export const ProfileIcon = icon(<><circle cx="12" cy="8" r="4" /><path d="M4 21c.6-4.500 3.500-7 8-7s7.400 2.500 8 7" /></>);
export const HeartIcon = icon(<path d="M12 20.500S3 15.300 3 8.900A4.900 4.900 0 0 1 12 6.200a4.900 4.900 0 0 1 9 2.700c0 6.400-9 11.600-9 11.600z" />, true);
export const CommentIcon = icon(<path d="M12 3C6.500 3 2 6.700 2 11.300c0 2.700 1.600 5 4 6.500V21.500l4-2.200c.7.1 1.300.2 2 .2 5.500 0 10-3.700 10-8.200S17.500 3 12 3z" />, true);
export const StarIcon = icon(<path d="m12 2.500 2.900 6 6.600.9-4.800 4.600 1.200 6.500L12 17.300l-5.900 3.200 1.200-6.500L2.500 9.400l6.600-.9z" />, true);
export const PlayIcon = icon(<path d="M7 4v16l13-8z" />, true);
export const PauseIcon = icon(<path d="M6 4h4v16H6zM14 4h4v16h-4z" />, true);
export const MutedIcon = icon(<path d="M4 9.500v5h3.500L12 19V5L7.500 9.500zM16 9.500l5 5m0-5-5 5" />);
export const SoundIcon = icon(<path d="M4 9.500v5h3.500L12 19V5L7.500 9.500zM16 9a4.500 4.500 0 0 1 0 6M18.500 6.500a8 8 0 0 1 0 11" />);
export const UpIcon = icon(<path d="m6 15 6-6 6 6" />);
export const DownIcon = icon(<path d="m6 9 6 6 6-6" />);
export const CloseIcon = icon(<path d="m6 6 12 12M18 6 6 18" />);
