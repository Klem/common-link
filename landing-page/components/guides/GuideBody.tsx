import Markdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';

/**
 * Markdown elements mapped onto the legal pages' classes of the mockup: `.legal-body` only styles
 * bare `h2`, `h3` and `p`, lists, tables, quotes and links need their class. A `#` heading becomes
 * an `h2`: the page keeps a single `h1`, the guide title. Raw HTML in the Markdown is not rendered.
 */
const COMPONENTS: Components = {
  h1: ({ node: _node, ...props }) => <h2 {...props} />,
  ul: ({ node: _node, ...props }) => <ul className="legal-list" {...props} />,
  ol: ({ node: _node, ...props }) => <ol className="legal-list" {...props} />,
  table: ({ node: _node, ...props }) => (
    <div className="legal-table-scroll">
      <table className="legal-table" {...props} />
    </div>
  ),
  blockquote: ({ node: _node, ...props }) => <blockquote className="legal-callout" {...props} />,
  a: ({ node: _node, ...props }) => <a className="legal-link" {...props} />,
};

/** Body of a guide, rendered server-side from its Markdown. */
export function GuideBody({ markdown }: { markdown: string }) {
  return (
    <Markdown remarkPlugins={[remarkGfm]} components={COMPONENTS}>
      {markdown}
    </Markdown>
  );
}
