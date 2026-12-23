import { ApiError } from './client';

const MESSAGES: Record<string, string> = {
  NETWORK: '连不上服务器，检查后端是否已启动',
  UNKNOWN: '服务器没有正常响应，检查后端是否已启动',
  COMMON_1000: '请求格式不对',
  COMMON_1001: '填写的内容不符合要求',
  COMMON_9999: '服务器出错了，稍后再试',
  AUTH_1001: '这个邮箱已经注册过，直接登录即可',
  AUTH_1002: '邮箱或密码不对',
  AUTH_1003: '账号已停用',
  AUTH_1004: '登录已过期，请重新登录',
  AUTH_1005: '登录已失效，请重新登录',
  AUTH_1006: '失败次数太多，15 分钟后再试',
  AUTH_1007: '登录已过期，请重新登录',
  AUTH_1008: '登录服务暂时不可用，稍后再试',
  USER_1001: '用户不存在',
  USER_1002: '不能关注自己',
  VIDEO_1001: '视频不存在或已删除',
  VIDEO_1002: '上传的文件不完整，请重新上传',
  VIDEO_1003: '对象存储不可用，检查 RustFS 是否启动、存储桶是否已创建',
  VIDEO_1004: '上传已失效，请重新上传',
  INTERACTION_1001: '视频不存在或已删除',
  INTERACTION_1002: '点赞太频繁，休息一分钟',
  INTERACTION_1003: '点赞暂时不可用，稍后再试',
  INTERACTION_1005: '评论不存在或已删除',
  INTERACTION_1006: '只能删除自己的评论',
};

export function describeError(failure: unknown): string {
  if (failure instanceof ApiError) return MESSAGES[failure.code] ?? failure.message;
  return failure instanceof Error ? failure.message : '出错了，稍后再试';
}
