import React, { useEffect, useState } from 'react';
import {
  Code2,
  Download,
  Copy,
  Check,
  FileCode,
  Sparkles,
  Wrench,
  X,
  Github,
} from 'lucide-react';

export interface AndroidSourceFile {
  id: string;
  relativePath: string;
  category: 'new' | 'modified';
  titleRu: string;
  titleEn: string;
  summaryRu: string;
  summaryEn: string;
  language: 'kotlin' | 'java' | 'xml' | 'yaml' | 'groovy';
  content: string;
  lineCount: number;
}

interface SourceCodeDrawerProps {
  open: boolean;
  lang: 'ru' | 'en';
  onClose: () => void;
}

export const SourceCodeDrawer: React.FC<SourceCodeDrawerProps> = ({
  open,
  lang,
  onClose,
}) => {
  const [files, setFiles] = useState<AndroidSourceFile[]>([]);
  const [selectedId, setSelectedId] = useState<string>('build_apk.yml');
  const [loading, setLoading] = useState<boolean>(false);
  const [copied, setCopied] = useState<boolean>(false);

  useEffect(() => {
    if (!open || files.length > 0) return;
    setLoading(true);
    fetch('/api/android-files')
      .then((r) => r.json())
      .then((data) => {
        if (Array.isArray(data.files)) {
          setFiles(data.files);
          if (data.files.length > 0) {
            setSelectedId(data.files[0].id);
          }
        }
      })
      .catch((err) => console.error('Failed to load Android files:', err))
      .finally(() => setLoading(false));
  }, [open, files.length]);

  if (!open) return null;

  const currentFile = files.find((f) => f.id === selectedId) || files[0];

  const handleCopy = () => {
    if (!currentFile) return;
    navigator.clipboard.writeText(currentFile.content);
    setCopied(true);
    setTimeout(() => setCopied(false), 1800);
  };

  return (
    <div
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/75 p-2 sm:p-4 backdrop-blur-xs"
      role="dialog"
      aria-modal="true"
    >
      <div className="flex h-[92vh] w-full max-w-6xl flex-col overflow-hidden rounded-[24px] border border-[#3F484A] bg-[#171D1E] text-[#DEE3E5] shadow-2xl">
        {/* Header */}
        <div className="flex flex-wrap items-center justify-between gap-3 border-b border-[#2B3335] bg-[#1B2122] px-5 py-3.5">
          <div className="flex items-center gap-2.5">
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-[#004F58] text-[#7FD1DE]">
              <Code2 className="h-5 w-5" />
            </div>
            <div>
              <h2 className="text-base font-semibold text-[#DEE3E5]">
                {lang === 'ru'
                  ? 'Объединённый проект: SamsungRegionOverride + carrier-ims-for-pixel + GitHub Actions APK'
                  : 'Merged Project: SamsungRegionOverride + carrier-ims-for-pixel + GitHub Actions APK'}
              </h2>
              <p className="text-xs text-[#899295]">
                {lang === 'ru'
                  ? 'Загрузите архив в свой GitHub-репозиторий — workflow build_apk.yml автоматически соберёт и подпишет готовый .apk без Android Studio'
                  : 'Push this archive to GitHub — build_apk.yml automatically compiles and signs the ready-to-install .apk without Android Studio'}
              </p>
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <a
              href="/api/download-workflow"
              download="build_apk.yml"
              className="inline-flex items-center gap-1.5 rounded-xl border border-[#3F484A] bg-[#252B2C] px-3 py-2 text-xs font-semibold text-[#DEE3E5] transition hover:border-[#7FD1DE] hover:bg-[#303637]"
            >
              <Github className="h-4 w-4 text-[#7FD1DE]" />
              <span>build_apk.yml</span>
            </a>
            <a
              href="/api/download-project"
              download="RegionOverride-PixelIMS-Merged-Project.tar.gz"
              className="inline-flex items-center gap-2 rounded-xl bg-[#7FD1DE] px-3.5 py-2 text-xs font-semibold text-[#00363D] transition hover:bg-[#9BE0EC]"
            >
              <Download className="h-4 w-4" />
              <span>
                {lang === 'ru'
                  ? 'Скачать полный проект + GitHub Actions (.tar.gz)'
                  : 'Download Merged Project + GitHub Actions (.tar.gz)'}
              </span>
            </a>
            <button
              type="button"
              onClick={onClose}
              className="flex h-9 w-9 items-center justify-center rounded-xl bg-[#252B2C] text-[#BFC8CA] transition hover:bg-[#303637] hover:text-white"
              aria-label="Close"
            >
              <X className="h-5 w-5" />
            </button>
          </div>
        </div>

        {/* Body */}
        <div className="flex min-h-0 flex-1 flex-col md:flex-row">
          {/* File list sidebar */}
          <div className="w-full shrink-0 overflow-y-auto border-b border-[#2B3335] bg-[#13191A] p-3 md:w-80 md:border-r md:border-b-0">
            <div className="mb-2 px-2 text-[11px] font-semibold tracking-wider text-[#899295] uppercase">
              {lang === 'ru'
                ? `Файлы объединённого проекта (${files.length})`
                : `Merged Project Files (${files.length})`}
            </div>
            {loading ? (
              <div className="p-4 text-xs text-[#899295]">
                {lang === 'ru' ? 'Загрузка файлов проекта...' : 'Loading project files...'}
              </div>
            ) : (
              <div className="space-y-1">
                {files.map((file) => {
                  const active = file.id === currentFile?.id;
                  return (
                    <button
                      key={file.id}
                      type="button"
                      onClick={() => setSelectedId(file.id)}
                      className={`flex w-full items-start gap-2.5 rounded-xl px-3 py-2.5 text-left transition ${
                        active
                          ? 'bg-[#004F58]/70 text-[#7FD1DE] ring-1 ring-[#7FD1DE]/40'
                          : 'text-[#BFC8CA] hover:bg-[#1E2526]'
                      }`}
                    >
                      <FileCode className="mt-0.5 h-4 w-4 shrink-0 text-[#7FD1DE]" />
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center justify-between gap-1.5">
                          <span className="truncate font-mono text-xs font-semibold">
                            {file.id}
                          </span>
                          <span
                            className={`shrink-0 rounded px-1.5 py-0.5 text-[10px] font-bold uppercase ${
                              file.category === 'new'
                                ? 'bg-[#005228] text-[#7BD69B]'
                                : 'bg-[#252B2C] text-[#7FD1DE]'
                            }`}
                          >
                            {file.category === 'new'
                              ? lang === 'ru'
                                ? 'НОВЫЙ'
                                : 'NEW'
                              : lang === 'ru'
                              ? 'СМЕРДЖЕН'
                              : 'MERGED'}
                          </span>
                        </div>
                        <p className="mt-0.5 line-clamp-1 text-[11px] text-[#899295]">
                          {file.relativePath}
                        </p>
                      </div>
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          {/* Code viewer */}
          <div className="flex min-w-0 flex-1 flex-col bg-[#0E1415]">
            {currentFile && (
              <>
                <div className="flex flex-wrap items-center justify-between gap-2 border-b border-[#252B2C] bg-[#171D1E] px-4 py-3">
                  <div className="min-w-0 flex-1">
                    <div className="flex items-center gap-2">
                      {currentFile.category === 'new' ? (
                        <Sparkles className="h-4 w-4 shrink-0 text-[#7BD69B]" />
                      ) : (
                        <Wrench className="h-4 w-4 shrink-0 text-[#7FD1DE]" />
                      )}
                      <h3 className="truncate text-sm font-semibold text-[#DEE3E5]">
                        {lang === 'ru' ? currentFile.titleRu : currentFile.titleEn}
                      </h3>
                    </div>
                    <p className="mt-1 text-xs text-[#BFC8CA]">
                      {lang === 'ru' ? currentFile.summaryRu : currentFile.summaryEn}
                    </p>
                    <p className="mt-1 font-mono text-[11px] text-[#7FD1DE]">
                      {currentFile.relativePath} ({currentFile.lineCount}{' '}
                      {lang === 'ru' ? 'строк' : 'lines'})
                    </p>
                  </div>

                  <button
                    type="button"
                    onClick={handleCopy}
                    className="inline-flex items-center gap-1.5 rounded-xl border border-[#3F484A] bg-[#252B2C] px-3 py-1.5 text-xs font-medium text-[#DEE3E5] transition hover:bg-[#303637]"
                  >
                    {copied ? (
                      <>
                        <Check className="h-3.5 w-3.5 text-[#7BD69B]" />
                        <span className="text-[#7BD69B]">
                          {lang === 'ru' ? 'Скопировано' : 'Copied'}
                        </span>
                      </>
                    ) : (
                      <>
                        <Copy className="h-3.5 w-3.5" />
                        <span>{lang === 'ru' ? 'Копировать код' : 'Copy code'}</span>
                      </>
                    )}
                  </button>
                </div>

                <div className="flex-1 overflow-auto p-4 font-mono text-xs leading-relaxed text-[#DEE3E5]">
                  <pre className="whitespace-pre">{currentFile.content}</pre>
                </div>
              </>
            )}
          </div>
        </div>
      </div>
    </div>
  );
};
