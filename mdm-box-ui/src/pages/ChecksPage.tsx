import { PageHeader } from '@/components/Layout'
import { Empty } from '@/components/ui/alert'
import { Panel, PanelContent } from '@/components/ui/panel'

export function ChecksPage() {
  return <><PageHeader title="Проверки" description="Контроль качества данных и правил метамодели" />
    <div className="p-6"><Panel><PanelContent><Empty>Раздел в разработке. API пока не реализован.</Empty></PanelContent></Panel></div>
  </>
}
